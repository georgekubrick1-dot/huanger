import { routePublishRequest } from '../src/biz/copy';

declare const __dirname: string;

// 路线详情本人草稿的「发布」与对话路线卡的发布按钮替用户说同一句话(Kotlin `CardRules.publishText`)
it('发布话术与对话路线卡(BizStates.kt CardRules.publishText)逐字一致', () => {
  const fs = require('node:fs');
  const path = require('node:path');
  const kt = fs.readFileSync(
    path.resolve(
      __dirname,
      '../../app/src/main/java/ai/xianhuang/agent/ui/biz/BizStates.kt',
    ),
    'utf8',
  );
  const m = kt.match(
    /fun publishText\(title: String, id: String\): String = "(.*)"\n/,
  );
  expect(m).not.toBeNull();
  const kotlin = m![1]
    .replace('${title.trim()}', '江城一日')
    .replace('${id}', 'r1');
  expect(routePublishRequest(' 江城一日 ', 'r1')).toBe(kotlin);
  expect(kotlin).toBe('把路线「江城一日」发布到闲晃找搭子（路线编号 r1）');
});
