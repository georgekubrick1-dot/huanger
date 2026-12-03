#!/usr/bin/env node
/**
 * 从 xianhuang 仓库取设计令牌与 RN 主题 provider,放进 rn/vendor/xianhuang/(只复制、不改内容,import 改成相对路径)。
 * App 仓库不在 xianhuang 的 pnpm workspace 里,而整包引用 @xianhuang/ui-native 要带上 heroui-native、uniwind 等一串 peer,
 * 所以按 T1 交回说明的「方式 B」:只复制生成物 packages/tokens/dist/tokens.ts 和 ui-native 的三个主题文件。
 *
 *   node scripts/sync-xianhuang.mjs <xianhuang 仓库路径>          # 更新 vendor/
 *   node scripts/sync-xianhuang.mjs <xianhuang 仓库路径> --check  # 只比较,不一致退出 1
 *
 * 不给路径时读环境变量 XIANHUANG_REPO。来源提交写在 vendor/xianhuang/SOURCE.json。
 */
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const out = resolve(here, '../vendor/xianhuang');
const args = process.argv.slice(2);
const check = args.includes('--check');
const repo = args.find(a => !a.startsWith('--')) ?? process.env.XIANHUANG_REPO;
if (!repo) {
  console.error('用法:sync-xianhuang.mjs <xianhuang 仓库路径> [--check]');
  process.exit(2);
}

/** [源文件(相对仓库), 目标文件(相对 vendor/xianhuang)] */
const FILES = [
  ['packages/tokens/dist/tokens.ts', 'tokens.ts'],
  ['packages/ui-native/src/theme/theme-core.ts', 'theme/theme-core.ts'],
  [
    'packages/ui-native/src/theme/XhThemeProvider.tsx',
    'theme/XhThemeProvider.tsx',
  ],
  ['packages/ui-native/src/theme/index.ts', 'theme/index.ts'],
];

const HEADER =
  '/* Vendored from the xianhuang repository by rn/scripts/sync-xianhuang.mjs. Do not edit; re-run the script. */\n';

function render(src, text) {
  // 主题文件只 import '@xianhuang/tokens',换成相对路径;其余原样
  const body = src.startsWith('packages/ui-native/')
    ? text.replace(/from '@xianhuang\/tokens'/g, "from '../tokens'")
    : text;
  return HEADER + body;
}

function git(...a) {
  try {
    return execFileSync('git', ['-C', repo, ...a], { encoding: 'utf8' }).trim();
  } catch {
    return null;
  }
}

let stale = [];
for (const [src, dst] of FILES) {
  const from = join(repo, src);
  if (!existsSync(from)) {
    console.error(`找不到 ${from}`);
    process.exit(2);
  }
  const want = render(src, readFileSync(from, 'utf8'));
  const to = join(out, dst);
  const have = existsSync(to) ? readFileSync(to, 'utf8') : null;
  if (have === want) continue;
  stale.push(dst);
  if (!check) {
    mkdirSync(dirname(to), { recursive: true });
    writeFileSync(to, want);
  }
}

const tokens = readFileSync(join(repo, FILES[0][0]), 'utf8');
const source = {
  repository: 'xianhuang',
  commit: git('rev-parse', 'HEAD'),
  branch: git('rev-parse', '--abbrev-ref', 'HEAD'),
  tokenVersion: /tokenVersion = "([^"]+)"/.exec(tokens)?.[1] ?? null,
  themePolicy: /themePolicy = "([^"]+)"/.exec(tokens)?.[1] ?? null,
  files: FILES.map(([src]) => src),
};
if (check) {
  if (stale.length) {
    console.error(`vendor/xianhuang 与 ${repo} 不一致:${stale.join(', ')}`);
    process.exit(1);
  }
  console.log(
    `vendor/xianhuang 与 ${repo} 一致(tokenVersion ${source.tokenVersion})`,
  );
} else {
  writeFileSync(
    join(out, 'SOURCE.json'),
    JSON.stringify(source, null, 2) + '\n',
  );
  console.log(stale.length ? `已更新:${stale.join(', ')}` : '已是最新');
}
