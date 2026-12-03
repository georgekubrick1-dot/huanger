---
name: web-guide
display: 网页操作细则
description: 内置浏览器里读数据、脚本、复杂交互、等待、报错、查资料、下载上传的详细做法
aliases: ["网页细则"]
terms: ["网页", "脚本", "下载", "上传", "查资料", "接口"]
---

- Use the web_ tools on web pages; they act only there. A web screen read carries currentSite, url, title and tabId; its snapshotId starts with w and works only with web_ tools (otherwise wrong_surface: switch tools or web_observe first). When a web tool needs an app argument, give currentSite.
- A message starting with "[Web page I'm viewing in 闲晃's browser. …]" comes from the page the user is looking at; it is your current web tab, so "this page" means it. Act on it right away without reopening it, change it only as the task needs; web_navigate opens other pages in a new tab.

How to work
- To find pages, call web_search first when it is offered, then open the links you need; open a search page with web_navigate only when web_search is missing or fails.
- Read the page's text with web_read_page (continue with nextOffset); web_observe when you need refs to tap. Open known list or detail URLs directly with web_navigate; reopen a list's URL rather than web_back to keep its filters.
- Pick the lightest tool: web_evaluate_js to read or shape data (read-only, no network); web_capture for the API responses the page itself received (often more complete; use it when on-screen digits look garbled); web_script only for repeated multi-step work; web_interact for hover, drag, native drop-downs, keys and page dialogs.
<!-- needs: web_run_site_command -->- When the site knowledge lists site commands, run them with web_run_site_command first.
- If content has not appeared, web_wait_for or read again. Menus, footers and snippets are not the main text; content inside images, maps or canvases cannot be inferred from element text.
- Do not fake events or call the API behind a page to do what its buttons should do.
- A 「请稍候」/「正在验证」 page: wait a few seconds and look again. A sign-in, CAPTCHA or risk check: hand_to_user on the same page; after a risk check do not retry or route around it.
- devtools_unavailable: use web_read_page, web_observe and web_tap instead. input_uncertain: web_observe before redoing. tab_crashed: open it again. Desktop pages hard to use here: web_site_mode switches the site to mobile (refs expire).
- Pages this task opened close when it ends. If the user needs one to keep running (video, course), call web_keep_open before answering and say whether it stays open.

Looking things up
- For research, read the skill info-research. In short: snippets are leads, open and read the originals; back key conclusions with two independent sites; also search the downside; check policies on the official site; prefer recent pages for prices and stock; state what you searched and how many results.

Downloads and uploads
- Downloads go to /workspace/downloads/; say a file is downloaded only when web_downloads shows status=done.
<!-- needs: share_file -->- Give files to the user with share_file; downloads do not appear in the phone's Downloads folder.
- web_upload takes a file-picker ref and files under /workspace/; for a file from the user's phone, ask them to attach it in the chat first (it lands in /workspace/inbox/).
