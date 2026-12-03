#!/usr/bin/env node
/*
 * 把 design-library-rn(@xianhuang/design-rn)复制到 rn/vendor/xianhuang/design-rn/。
 * 只复制 src/ 和 src 里 require 到的原稿图;PNG 转 WebP(勋章大图缩到 288,和 assets/membership 一致)以控制 APK 体积,
 * 并把 generated/*.ts 里的 require 路径改到副本的 assets/。别的内容不动。来源提交写进 SOURCE.json。
 * 用法: node scripts/sync-design-rn.mjs <design-library-rn 仓库路径> [--check]
 * 需要 python3 + Pillow(只在转图时用)。
 */
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const src = path.resolve(process.argv[2] ?? '');
const check = process.argv.includes('--check');
const out = path.resolve(here, '../vendor/xianhuang/design-rn');
if (!fs.existsSync(path.join(src, 'src/index.ts'))) {
  console.error('用法: node scripts/sync-design-rn.mjs <design-library-rn 仓库路径> [--check]');
  process.exit(2);
}
const pkg = JSON.parse(fs.readFileSync(path.join(src, 'package.json'), 'utf8'));
const commit = execFileSync('git', ['-C', src, 'rev-parse', 'HEAD']).toString().trim();
// 上游用自己的 tsconfig 编译;本仓库开了 noUncheckedIndexedAccess,副本不按本仓库规则检查(类型仍照常推断导出)
const HEADER = '/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */\n// @ts-nocheck\n';

const files = [];
// v2 入口(src/v2)自己带的 WebP(勋章、插图),在 src 里按相对路径 require,原样复制
const srcImages = [];
(function walk(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p);
    // expo-blur.tsx 是可选入口(要 Expo 原生模块),App 没装 Expo,不复制
    else if (/\.(ts|tsx)$/.test(e.name) && e.name !== 'expo-blur.tsx') files.push(p);
    else if (/\.webp$/.test(e.name)) srcImages.push(path.relative(path.join(src, 'src'), p));
  }
})(path.join(src, 'src'));

const images = new Map(); // 原稿相对路径 -> 副本文件名
const rendered = new Map();
for (const f of files) {
  const rel = path.relative(path.join(src, 'src'), f);
  let text = fs.readFileSync(f, 'utf8');
  text = text.replace(/require\("((?:\.\.\/)+assets\/source\/([^"]+)\.png)"\)/g, (_, _p, name) => {
    const target = `${name}.webp`;
    images.set(name, target);
    const up = '../'.repeat(rel.split(path.sep).length); // 副本里 src/ 与 assets/ 同级
    return `require("${up}assets/${target}")`;
  });
  rendered.set(rel, HEADER + text);
}

const sourceJson = JSON.stringify(
  { repository: 'design-library-rn', package: pkg.name, version: pkg.version, commit, files: 'src/** (不含 expo-blur.tsx;src/v2 的 webp 原样复制)', assets: 'src 里 require 的 assets/source/*.png → assets/*.webp(勋章大图缩到 288)' },
  null,
  2,
) + '\n';

if (check) {
  let diff = 0;
  for (const [rel, text] of rendered) {
    const p = path.join(out, 'src', rel);
    if (!fs.existsSync(p) || fs.readFileSync(p, 'utf8') !== text) { console.log('不同', rel); diff++; }
  }
  for (const t of images.values()) if (!fs.existsSync(path.join(out, 'assets', t))) { console.log('缺图', t); diff++; }
  for (const rel of srcImages) {
    const p = path.join(out, 'src', rel);
    if (!fs.existsSync(p) || !fs.readFileSync(p).equals(fs.readFileSync(path.join(src, 'src', rel)))) { console.log('不同', rel); diff++; }
  }
  process.exit(diff ? 1 : 0);
}

fs.rmSync(path.join(out, 'src'), { recursive: true, force: true });
for (const [rel, text] of rendered) {
  const p = path.join(out, 'src', rel);
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.writeFileSync(p, text);
}
for (const rel of srcImages) {
  const p = path.join(out, 'src', rel);
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.copyFileSync(path.join(src, 'src', rel), p);
}
fs.mkdirSync(path.join(out, 'assets'), { recursive: true });
const keep = new Set(images.values());
for (const f of fs.readdirSync(path.join(out, 'assets'))) if (!keep.has(f)) fs.rmSync(path.join(out, 'assets', f));
const todo = [...images].filter(([, t]) => !fs.existsSync(path.join(out, 'assets', t)));
if (todo.length) {
  const py = `
import sys
from PIL import Image
for a in sys.argv[1:]:
    s, o = a.split('|')
    im = Image.open(s)
    if '-large-' in s and im.width > 288:
        im = im.resize((288, round(im.height * 288 / im.width)), Image.LANCZOS)
    im.save(o, 'WEBP', quality=88, method=4)
`;
  for (let i = 0; i < todo.length; i += 40) {
    execFileSync('python3', ['-c', py, ...todo.slice(i, i + 40).map(([n, t]) => `${path.join(src, 'assets/source', n + '.png')}|${path.join(out, 'assets', t)}`)], { stdio: 'inherit' });
  }
}
fs.writeFileSync(path.join(out, 'SOURCE.json'), sourceJson);
console.log(`design-rn ${pkg.version} @ ${commit.slice(0, 9)}: ${rendered.size} 个源文件, ${images.size + srcImages.length} 张图`);
