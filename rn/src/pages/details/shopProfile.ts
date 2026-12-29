/**
 * 店铺画像的清理,逐条照 Compose `ShopProfile.clean`(DetailScreens.kt):数据侧生成的 Markdown 去掉引用标记
 * (`[f:…]`、`[e:1]`…),去掉和页面顶上重复的店名标题、一句话(引用块)与「基本信息」段;全是重复内容时为 null。
 */
const CITE = /\[(?:f|e|s|r):[^\]]*]/g;
const DUP_SECTIONS = new Set(['基本信息']);

export function cleanShopProfile(
  raw: string | null | undefined,
): string | null {
  const text = raw?.replace(CITE, '');
  if (!text || !text.trim()) {
    return null;
  }
  const out: string[] = [];
  let skipping = false;
  for (const line of text.split(/\r?\n/)) {
    const t = line.trim();
    if (t.startsWith('# ')) {
      continue;
    }
    if (t.startsWith('>')) {
      continue;
    }
    if (t.startsWith('## ')) {
      skipping = DUP_SECTIONS.has(t.slice(3).trim());
      if (!skipping) {
        out.push(line);
      }
      continue;
    }
    if (skipping) {
      continue;
    }
    out.push(line.replace(/\s+$/, ''));
  }
  const s = out
    .join('\n')
    .trim()
    .replace(/\n{3,}/g, '\n\n');
  return s ? s : null;
}

/** 画 Markdown 用的块(只认店铺画像里会出现的:标题、列表、段落)。 */
export type MdBlock =
  | { kind: 'heading'; level: number; text: string }
  | { kind: 'item'; marker: string; text: string }
  | { kind: 'para'; text: string };

export function mdBlocks(md: string): MdBlock[] {
  const blocks: MdBlock[] = [];
  let para: string[] = [];
  const flush = () => {
    if (para.length) {
      blocks.push({ kind: 'para', text: para.join(' ') });
      para = [];
    }
  };
  for (const raw of md.split('\n')) {
    const line = raw.trim();
    const h = /^(#{1,6})\s+(.*)$/.exec(line);
    const ul = /^[-*+]\s+(.*)$/.exec(line);
    const ol = /^(\d+)[.)]\s+(.*)$/.exec(line);
    if (!line) {
      flush();
    } else if (h) {
      flush();
      blocks.push({ kind: 'heading', level: h[1]!.length, text: h[2]! });
    } else if (ul) {
      flush();
      blocks.push({ kind: 'item', marker: '•', text: ul[1]! });
    } else if (ol) {
      flush();
      blocks.push({ kind: 'item', marker: `${ol[1]}.`, text: ol[2]! });
    } else {
      para.push(line);
    }
  }
  flush();
  return blocks;
}

/** 行内的 **粗体**:拆成 [文字, 是否粗体]。 */
export function mdInline(text: string): Array<[string, boolean]> {
  const parts: Array<[string, boolean]> = [];
  const re = /\*\*([^*]+)\*\*/g;
  let last = 0;
  let m: RegExpExecArray | null;
  while ((m = re.exec(text))) {
    if (m.index > last) {
      parts.push([text.slice(last, m.index), false]);
    }
    parts.push([m[1]!, true]);
    last = m.index + m[0].length;
  }
  if (last < text.length) {
    parts.push([text.slice(last), false]);
  }
  return parts;
}
