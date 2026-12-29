# Format of built-in knowledge and skills

[简体中文](knowledge-format.md) | English

Knowledge and skills ship with the app, under `knowledge/apps/`, `knowledge/sites/` and `skills/` in `core/src/main/resources/`. A user's own personal skills are drafted by Huanger on the phone as it learns. App knowledge is also extended on the phone as Huanger learns: the addition is a facts-only list (each line starts with `- `), likewise only facts and no methods or rules, appended after the built-in APP.md (see "Knowledge and skills" in `docs/dev/architecture.md`).

Three kinds of file, each with one job:

| File | Covers | Does not cover |
|---|---|---|
| `knowledge/apps/<id>/APP.md` | What the app is, how its UI is organized, what features it has, what can be seen in it | Rules of behavior, ways of doing things |
| `knowledge/sites/<main-domain>/SITE.md` | What the website is, how its pages and URLs are organized, what features it has, public APIs | Rules of behavior, ways of doing things |
| `skills/<id>/SKILL.md` | How to do a kind of task (a reusable method that can span apps and websites) | Methods specific to one industry or product category |

## Common requirements

- **Facts only.** Rules such as authorization, confirmation, stop conditions, "don't make things up" or "hand over to the user" belong to the general guidelines and the approval layer, not to knowledge.
- **Write it in 晃儿's own words.** Avoid format jargon such as 「本批」 ("this batch"), 「证据」 ("evidence"), 「总则」 ("general rules"), 「通道」 ("channel") and "scope/stops/features". The app is called 闲晃; the agent calls itself 晃儿.
- **Write it in Chinese.** App/site docs and scenario skill bodies, confirm points and done criteria are Chinese; copy on-screen text exactly. The rule-heavy ability skills (task-rules, phone-guide, answer-rules, web-guide) extend the system prompt and stay English. One language per paragraph.
- **Payment is not a confirm point.** 晃儿 orders and pays as asked and hands over only the payment identity check (password, fingerprint, face, SMS code); 先用后付 / 免密支付 and new fees are stopped by code. Knowledge states facts only ("the checkout often pre-selects 先用后付"), never "the user must confirm before paying".
- **Descriptions don't cite skills.** A skill may name an app or website (`app:<id>`, `site:<domain>`); an app or website description never says "follow skill XX".
- **Describe what happens as what happens.** Write "the 'Delivery' tile in the home grid and the 'Delivery' tab at the bottom are two different entry points; the first opens the delivery channel", not "don't tap the bottom tab".
- When describing UI, say "screen", "page", "entry point", "button"; don't say "look at the screen".
- Keep the body under 1,200 characters for a scenario skill, 1,500 for an app, 2,500 for a site. Put large reference material (station code tables, URL formats, search syntax) in `references/`, and say in the body when to read which attachment.
- A scenario skill's `terms` has at least 6 entries, mostly colloquial Chinese (formal wording, everyday phrasing, common abbreviations); add English only where users really type it.
- Keep facts such as package names, domains, URLs, API endpoints and field names exactly as they are. If you're not sure of a fact, leave it out.

Existing knowledge is written in Chinese; new files can be written in English. The examples below keep the Chinese values from real files.

## APP.md

```markdown
---
name: example-app                     # directory name: lowercase letters, digits, hyphens
display: 示例 App
description: 视频、直播与动态(at most 60 characters: what this app can do)
packages: ["com.example.app", "com.example.app.lite"]
package_aliases: ["国际版 | com.example-app.app.in"]     # optional: which package a given name refers to
aliases: ["示例", "示例 App"]
sites: ["example.com"]            # optional: matching website knowledge
open: 示例 App                       # name used to open the app
pace: careful                      # optional: this app limits how fast it can be used (acting too fast or viewing too much gets blocked, asks for verification or logs you out)
links: ["首页 | example://... | com.example.app"]       # optional
---
## 是什么 (What it is)
One or two sentences: what service the app provides; if it has several separate packages, what each one is.

## 界面 (UI)
Main pages, bottom tabs, the search entry point, where common features are.

## 功能 (Features)
- **Feature name**: how to get there; whether sign-in is needed; what information it shows (prices, status, fields).

## 已知现象 (Known behavior)
Entry points that are easy to confuse, common pop-ups, quirks in loading or refreshing. Leave this section out if there is nothing to say.
```

## SITE.md

```markdown
---
name: example.com                  # main domain
display: 示例 App
description: 视频、搜索与用户主页
domains: ["example.com", "ex.am"]
aliases: ["示例", "example"]
apps: ["example-app"]                   # optional: matching app knowledge
open: example.com                  # URL used to open it
mode: desktop                      # desktop / mobile: which version of the pages to use
pace: careful                      # optional: this website limits how fast it can be browsed (viewing too fast or too much gets blocked)
links: ["..."]                     # optional
---
## 是什么 (What it is)

## 页面与网址 (Pages and URLs)
Main pages, how URLs are written (formats with parameters), the search entry point.

## 功能 (Features)
- **Feature name**: on which page; whether sign-in is needed; what information it shows.

## 接口 (APIs)
Optional: addresses, parameters and response formats of public APIs.

## 已知现象 (Known behavior)
Optional.
```

`pace` is a fact about the website, not a rule for the model. The only allowed value is `careful`, meaning the website limits how fast one visitor can browse (turning pages or opening details too fast or too often gets blocked or asks for verification); leaving it out means there is no such limit. On a website marked `careful`, Huanger waits longer before moving to another page on the same site (about 10–22 seconds, longer the more it has viewed, at most 30 seconds), and the number of pages it views on that site in one task is capped lower (20 pages on an ordinary site, 12 on these; the count restarts after the user agrees to keep going; it only limits browsing, and stops applying once an outward action such as sending or submitting has succeeded on that site). Checked at build time: apps and websites may set it (skills may not), and a wrong value fails the build.

`pace` on an app is the same kind of fact: an app marked `careful` limits how fast one account can act (tapping too fast or scrolling too much gets blocked, asks for verification, or even logs you out). Huanger recognizes the app by package name (any of those in `packages`) and waits longer before each step (about 2.5–5 seconds on a new screen, plus reading time based on how much text the screen has, at most 15 seconds; about 1–2 seconds when continuing on the same screen), now and then scrolls down a little while waiting, and types more slowly. In one task it moves to a new screen in that app at most 24 times (opening and going back each count once; scrolling to read the same page doesn't; the count restarts after the user agrees to keep going; it stops applying once an outward action such as sending or submitting has succeeded). None of this applies when the operation pace in Settings is set to "Fast".

A website directory can have `scripts/`: site commands (.js files with a `/* huanger-command` header) or sandbox scripts (listed in `scripts/manifest.json`).

## SKILL.md

Same format as the personal skills Huanger drafts as it learns (see `prompts/roles/skill_draft.md`):

```markdown
---
name: pdf-text
display: 取 PDF 文字
description: one sentence: when to use this skill
aliases: ["读 PDF", "PDF 转文字"]
apps: []                           # optional: app knowledge names it uses
sites: []                          # optional: website knowledge names it uses
---
## 入口 (Entry point)
## 步骤 (Steps)
## 容易出错的地方 (Common mistakes)
## 怎样算办成(核实证据) (What counts as done, and how to check)
## 什么时候停下交给用户 (When to stop and hand over to the user)
```

A skill describes how to do "this kind of task", regardless of industry or product category. It can come with `references/` attachments and `scripts/`.

## Header fields to keep or drop

Drop: `risk`, `status`, `updated`, `verified_on` (metadata not used at runtime).
`terms` is for skills only; apps and websites use `aliases`.

## How the agent uses these files

Knowledge (apps and websites) and skills each have a pair of "search / read" tools:

| Tool | Searches | Parameters |
|---|---|---|
| `knowledge_search` | App and website knowledge, up to 10 entries of `{name, display, kind, description}` | `query`; optional `kind` (`app` / `site`) |
| `knowledge_read` | Reads one piece of app or website knowledge, or one of its attachments | `name` (can be written as `app:<id>` or `site:<domain>`); optional `file_path` (an attachment in `references/`) |
| `skill_search` | Skills, built-in and the user's personal ones together, up to 10 entries | `query` |
| `skill_read` | Reads a full skill, or one of its attachments | `name` (can be written as `skill:<id>`, or `personal:<id>` for a personal skill); optional `file_path` |

- When Huanger enters an app or website, the body of its knowledge has already been given to the model; `knowledge_read` is mainly for reading attachments, or for apps and websites it hasn't entered yet.
- The results of `knowledge_read` and `skill_read` list runnable scripts and their `scriptSource`; run them in the sandbox with `run_bundled_script` (`source`, `script`, `args`), see `docs/dev/skill-scripts.md`.
- A website's site commands run by name with `web_run_site_command`, read-only like `web_evaluate_js`.
- Tool names that appear in knowledge, skills and prompts must be currently registered tools; a test checks this.

## Served from the server (since 0.7.3.7)

App knowledge (`APP.md`) can also be served by the server, so it can change without a release: `GET /v1/huanger/knowledge?format=1`, sending the last ETag (304 when unchanged).
When signed in it sends the sign-in header (the server may roll out per account); the stored copy remembers which account fetched it, and after switching accounts the previous one is not used and it fetches again (same as the assist materials).
The copy in the package always stays as the fallback. The code is in `core/src/main/kotlin/ai/xianhuang/agent/core/knowledge/RemoteKnowledge.kt` (parsing, checks, overlay)
and `app/src/main/java/ai/xianhuang/agent/settings/RemoteKnowledgeStore.kt` (fetching, storage).

- **Shape**: `{format: 1, revision, updated, entries: [{kind: "app", name, revision, minClient, appVersions, text}]}`. `text` is a whole APP.md (header and body),
  written as described above; this format only takes `kind` `app` and skips the rest.
- **Overlay**: a served copy replaces the packaged one with the same name as a whole (the packaged `references/` attachments can still be read); names not in the package are added; packaged copies not served stay.
  Every 200 replaces the local cache as a whole, so removing an entry on the server rolls that app back to the packaged copy. Unreachable, not JSON, unknown format or too large: keep what is in use.
- **Revision**: the package carries a knowledge revision (`core/src/main/resources/knowledge/revision.txt`). Entries whose `revision` is not above it are not used,
  so an old cache never overrides a newer package after an upgrade; the ETag remembers the app version it was stored with and is not sent on the first fetch after an upgrade. When a release takes the served knowledge into the package, set this number to the server's revision at that time.
- **Scope**: an entry whose `minClient` (lowest Huanger version it applies to, 0.7.3.7 if absent; channel suffixes ignored) is newer than this app is not used; with `appVersions` (target app versionCode range,
  written like the page rules' `versionRange`), an entry is not used when the installed app is outside the range or its version can't be read.
- **Checks**: whole response at most 2 MiB and 500 entries; each `text` at most 8,000 characters, body and `description` limited as in the package; the header may only use app knowledge keys,
  `display`, `description`, `packages` and `open` are required, `pace` can only be `careful`. An entry that fails is not used (the packaged copy is), others still are.
- **Links**: header `links` are put on the `phone_open_link` allow list during a task (a link with `{keyword}` also matches when the model has filled the word in itself; a missing package is taken from the listed entry, or from the one listed app that is installed; any other change does not match), so each must be written as "name | uri | package", with one of the entry's own packages,
  pass the open_link rules, and not be a payment (recognized the same way as the server check, see `RemoteKnowledge.payLike`), install, call or SMS link;
  at most 8, each at most 512 characters. One bad link and the whole entry is not used.
- **When it fetches**: at cold start when the last check was more than 5 minutes ago; when coming to the foreground at least 10 minutes after the last fetch and every 30 minutes while running, together with the page rules.
- **How it is used**: when a task starts, the usable served entries are laid over the knowledge store and catalog, and given to the model at the start and when entering an app mid-task as before; the system prompt and tool table never change mid-task.
  Which ones were used is written to the run record as a knowledge_remote event (`rev=<revision> apps=<name>@<revision>`). Usage stats only report packaged names.
