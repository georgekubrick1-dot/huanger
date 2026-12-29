# 内置知识与技能的格式

简体中文 | [English](knowledge-format.en.md)

知识与技能随 App 发布,放在 `core/src/main/resources/` 下的 `knowledge/apps/`、`knowledge/sites/`、`skills/`;用户自己的个人技能由 Huanger 在手机上自学起草;App 知识也会在手机上自学补充,补充是一份只写事实的清单(每条「- 」开头),同样只写事实、不写做法和规定,附在内置 APP.md 后面(见 `docs/dev/architecture.md`「知识与技能」)。

三种文件,各管一件事:

| 文件 | 管什么 | 不管什么 |
|---|---|---|
| `knowledge/apps/<id>/APP.md` | 这个 App 是什么、界面怎么组织、有哪些功能、能看到什么 | 行为规定、做事方法 |
| `knowledge/sites/<主域名>/SITE.md` | 这个网站是什么、页面和网址怎么组织、有哪些功能、公开接口 | 行为规定、做事方法 |
| `skills/<id>/SKILL.md` | 一类事怎么做(可复用的方法,可跨 App/网站) | 某个行业、某个品类的专门做法 |

## 共同要求

- **只写事实**。授权、确认、停止条件、「不要编造」「交给用户」这类规定归通用准则和审批层,知识里不写。
- **用晃儿自己的话写**。这类格式词都不要:「本批」「证据」「总则」「通道」「scope/stops/features」。App 叫闲晃,Agent 自称晃儿。
- **用中文写**。App/网站说明和场景技能的正文、确认点、完成标准都用中文;原样照抄界面上的字。规则密集的能力技能
  (task-rules、phone-guide、answer-rules、web-guide)是系统提示词的延伸,用英文。一个段落只用一种语言。
- **付款不写成确认点**。晃儿按用户要求直接下单付款,只在支付验证(密码、指纹、人脸、短信码)交给用户;先用后付、免密支付和新费用由程序拦。
  知识里只写事实(「收银台常默认勾选先用后付」),不写「付款前必须让用户确认」。
- **说明不引用技能**。技能可以点名 App/网站(`app:<id>`、`site:<域名>`),App/网站说明里不出现「按 XX 技能」。
- **现象写成现象**。「首页网格里的『外卖』和底部标签的『外卖』是两个入口,前者进外卖频道」,而不是「勿点底部标签」。
- 讲界面时说「界面」「页面」「入口」「按钮」,不说「看屏幕」。
- 正文:场景技能不超过 1,200 字、App 说明不超过 1,500 字、网站说明不超过 2,500 字;大段资料(站名代码表、网址格式、搜索语法)放 `references/`,正文里写清什么时候去读哪个附件。
- 场景技能的 `terms` 至少 6 个,以中文口语为主(正式说法、口语、常见缩写);英文只写用户真会打的。
- 包名、域名、网址、接口地址、字段名这些事实原样保留;拿不准的事实宁可不写。

## APP.md

```markdown
---
name: example-app                     # 目录名,小写字母数字连字符
display: 示例 App
description: 视频、直播与动态(不超过 60 字,说这个 App 能做什么)
packages: ["com.example.app", "com.example.app.lite"]
package_aliases: ["国际版 | com.example-app.app.in"]     # 可选:某个叫法对应哪个包
aliases: ["示例", "示例 App"]
sites: ["example.com"]            # 可选:对应的网站知识
open: 示例 App                       # 打开 App 时用的名字
pace: careful                      # 可选:这个 App 限制操作快慢(操作太快、看得太多会被拦、要验证或退出登录)
links: ["首页 | example://... | com.example.app"]       # 可选
---
## 是什么
一两句:这个 App 提供什么服务,有几个独立的包时各是什么。

## 界面
主要页面、底部标签、搜索入口、常用功能在哪个位置。

## 功能
- **功能名**:从哪进去;要不要登录;能看到哪些信息(价格、状态、字段)。

## 已知现象
容易混的入口、常见弹窗、加载或刷新上的特点。没有就不写这一节。
```

## SITE.md

```markdown
---
name: example.com                  # 主域名
display: 示例 App
description: 视频、搜索与用户主页
domains: ["example.com", "ex.am"]
aliases: ["示例", "example"]
apps: ["example-app"]                   # 可选:对应的 App 知识
open: example.com                  # 打开时用的网址
mode: desktop                      # desktop / mobile:用哪种页面
pace: careful                      # 可选:这个网站限制浏览快慢(看得太快、太多会被拦)
links: ["..."]                     # 可选
---
## 是什么

## 页面与网址
主要页面、网址的写法(带参数的格式)、搜索入口。

## 功能
- **功能名**:在哪个页面;要不要登录;能看到哪些信息。

## 接口
可选:公开接口的地址、参数、返回格式。

## 已知现象
可选。
```

`pace` 是这个网站的一条事实,不是给模型的规定:只能写 `careful`,表示这个网站限制一个访客浏览的快慢(翻页、点开详情太快或太多会被拦、要验证);不写就是没有这种限制。写了 `careful` 的网站,Huanger 在同一个网站上换页之前停得更久(约 10–22 秒,看得越多越久,至多 30 秒),一个任务里在这个网站上看的页数上限也更低(普通网站 40 页,这类网站 30 页;用户答应接着看后重新计数;只管浏览,在这个网站上做成过发送、提交一类的对外动作之后就不再设)。构建时校验:App 和网站能写(技能不能写),值写错构建失败。

App 的 `pace` 是同样的事实:写了 `careful` 的 App 限制一个账号操作的快慢(点得太快、翻得太多会被拦、要验证,甚至退出登录)。Huanger 在这个 App 里按包名认出它(`packages` 里的哪一个都算),每一步之前停得更久(新的一屏约 2.5–5 秒,另按这一屏的字数加一段读的时间,至多 15 秒;同一屏上接着做约 1–2 秒),停留里偶尔轻轻往下划一点,打字也更慢;一个任务里在这个 App 里换到新的一屏至多 60 次(点开、返回各算一次,往下滚读同一页不算;用户答应接着看后重新计数;做成过发送、提交一类的对外动作之后不再设)。设置里操作节奏选「快」时这些都不做。

网站目录下可以有 `scripts/`:站点命令(带 `/* huanger-command` 头部的 .js)或沙箱脚本(列在 `scripts/manifest.json` 里)。

## SKILL.md

和自学沉淀的个人技能同一种格式(见 `prompts/roles/skill_draft.md`):

```markdown
---
name: pdf-text
display: 取 PDF 文字
description: 一句话:什么情况下用这份技能
aliases: ["读 PDF", "PDF 转文字"]
apps: []                           # 可选:用到的 App 知识名
sites: []                          # 可选:用到的网站知识名
---
## 入口
## 步骤
## 容易出错的地方
## 怎样算办成(核实证据)
## 什么时候停下交给用户
```

技能写「这类事」怎么做,不分行业和品类;可以带 `references/` 附件和 `scripts/` 脚本。

## 头部字段的去留

去掉:`risk`、`status`、`updated`、`verified_on`(运行时不用的元数据)。
`terms` 只留给技能用;App 和网站靠 `aliases`。

## Agent 怎么用这些文件

知识(App、网站)和技能各有一对「查找 / 阅读」工具:

| 工具 | 查什么 | 参数 |
|---|---|---|
| `knowledge_search` | App 与网站知识,最多 10 条 `{name, display, kind, description}` | `query`;可选 `kind`(`app` / `site`) |
| `knowledge_read` | 读一份 App 或网站知识,或它的附件 | `name`(可写成 `app:<id>`、`site:<域名>`);可选 `file_path`(`references/` 里的附件) |
| `skill_search` | 技能,内置的和用户的个人技能一起查,最多 10 条 | `query` |
| `skill_read` | 读一份技能全文,或它的附件 | `name`(可写成 `skill:<id>`、个人技能 `personal:<id>`);可选 `file_path` |

- 进入某个 App 或网站时,它的知识正文已经自动给了模型,`knowledge_read` 主要用来读附件,或读还没进入的 App/网站。
- `knowledge_read`、`skill_read` 的结果会列出可运行的脚本和它们的 `scriptSource`;用 `run_bundled_script`(`source`、`script`、`args`)在沙箱里运行,见 `docs/dev/skill-scripts.md`。
- 网站的站点命令用 `web_run_site_command` 按名字运行,和 `web_evaluate_js` 一样只读。
- 知识、技能、提示词里出现的工具名必须是现在登记的工具,由测试检查。


## 服务端下发(0.7.3.7 起)

App 知识(`APP.md`)也可以由服务端下发,不用发版就能改:`GET /v1/huanger/knowledge?format=1`,带上次的 ETag(没变回 304)。
登录了带登录头(服务端可按账号灰度),没登录不带;落盘的那份记着是哪个账号拉的,换账号后上个账号的不用、马上重拉(做法同四步法材料)。
包里那份一直在,是兜底。代码在 `core/src/main/kotlin/ai/xianhuang/agent/core/knowledge/RemoteKnowledge.kt`(解析、校验、叠加)
和 `app/src/main/java/ai/xianhuang/agent/settings/RemoteKnowledgeStore.kt`(拉取、落盘)。

- **形状**:`{format: 1, revision, updated, entries: [{kind: "app", name, revision, minClient, appVersions, text}]}`。`text` 是完整的 APP.md(头部加正文),
  写法和本文上面的要求一样;`kind` 这一版只认 `app`,别的跳过。
- **叠加**:下发的一份按名字整份顶掉包里同名的(包里的 `references/` 附件照旧能读),包里没有的是新增的;下发里没有的用包里的。
  每次 200 整份替换本机缓存,所以服务端删掉一条就是回滚到包里那份。拉不到、不是 JSON、格式不认、超大都沿用现在的。
- **修订号**:包里带「包内知识修订号」(`core/src/main/resources/knowledge/revision.txt`)。条目的 `revision` 不大于它的不用,
  App 升级后旧缓存不会盖掉新包;ETag 记着存它的 App 版本,升级后第一次拉取不带。发版时把服务端知识收进包里,就把这个数改成当时服务端的整份修订号。
- **适用范围**:`minClient`(最低适用的闲晃版本,不写按 0.7.3.7;比较时去掉渠道后缀)比本机新的不用;`appVersions`(目标 App 的 versionCode 范围,
  写法同页面规则的 `versionRange`)写了而本机那个 App 不在范围里、或读不到版本的不用。
- **校验**:整份不超过 2 MiB、条目不超过 500;每份 `text` 不超过 8,000 字符,正文、`description` 的上限和包内一样;头部只能用 App 知识的键,
  `display`、`description`、`packages`、`open` 必填,`pace` 只能是 `careful`。不合格的那一条不用(用包里的),别的照用。
- **跳转链接**:头部 `links` 进任务后会登记进 `phone_open_link` 的放行名单(带 `{keyword}` 的,模型把词直接填进空位也认成这一条;没写包名时用名单里这条链接的 App,同一条给了几个 App 的看手机上装了哪个,仍不止一个就退回说缺包名;别的改动不认),所以每条都要写成「名称 | uri | 包名」、包名是这份知识自己的、
  过 open_link 的规则,且不能是收付款(付款段的认法和服务端入库校验同一套,见 `RemoteKnowledge.payLike`)、安装、打电话发短信一类,
  最多 8 条、每条不超过 512 字符。一条不合格,这一份整份不用。
- **拉取时机**:冷启动距上次检查超过 5 分钟查一次;回到前台距上次满 10 分钟、进程活着每 30 分钟,和页面规则一起。
- **怎么用**:开任务时把本机能用的下发条目叠到知识库和目录上,开局和中途进入某个 App 时照旧给模型;任务中途不改系统提示和工具表。
  用上了哪些记进运行记录的 knowledge_remote 事件(`rev=<整份> apps=<名字>@<修订>`)。使用统计只报包里有的名字。
