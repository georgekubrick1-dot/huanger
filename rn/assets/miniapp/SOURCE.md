# 小程序素材副本

取自闲晃小程序的素材,
打包进 APK,不走网络。改名为下划线(安卓资源名要求),位图按 3 倍密度缩到用到的尺寸。

| 文件 | 原文件 | 处理 | 用在 |
| --- | --- | --- | --- |
| messages_notification_bell.png | messages-notification-bell-v1.png | 512→184 | 晃友页置顶「晃儿通知」 |
| notifications_route_order.png | notifications-route-order-v1.png | 512→184 | 晃儿通知:路线类 |
| notifications_dining_order.png | notifications-dining-order-v1.png | 512→184 | 晃儿通知:店铺 / 景区类 |
| notifications_system_order.png | notifications-system-order-v1.png | 512→184 | 晃儿通知:其他、本机提醒 |
| notifications_travel_photo_order.png | notifications-travel-photo-order-v1.png | 512→184 | 备用(旅拍类,huanger 暂无) |
| home_route_paper.webp | home-route-paper-figma-187-v2.png | 转 WebP q90(0.6.18 包体) | 发现页路线卡右侧纸张 |
| home_buddy.png | home-buddy-figma-125-v1.png | 原样 | 发现页「找晃友」分区标题 |
| home_create_route.png | home-create-route-294-v1.png | 原样 | 备用 |
| home_shop.png | home-shop-figma-125-v1.png | 原样 | 备用 |

## 店铺封面最终兜底

`shop_cover_fallback.webp`（浅色日景）与 `shop_cover_fallback_dark.webp`（深色夜景）来源于用户 2026-11-11 提供的两张同构图店铺插画，保留原图 1024×512 尺寸、转 WebP quality 90；原生同图副本在 `app/src/main/res/drawable-nodpi/`。根据 App 外观实时切换（包括手动指定深浅色），随 APK 打包，无网络依赖。店铺封面优先服务端的门头图 / 相册首图，仅完全无图片地址时使用；有图片时不加载默认图，包括加载中和加载失败；详情还会使用已经取到的相册首图，不为占位额外请求数据。景区、酒店、路线、头像和相册图片不使用该兜底。

店铺兜底插画按封面容器等比完整显示：RN 使用 `contain`，原生使用 `ContentScale.Fit`，不裁切、不拉伸；实际门头照片保持原有填充策略。

## 晃友页与私聊背景

2026-11-13 起晃友页（RN）和私聊页（原生）都改用 AI 对话页的暖光窗影，不再用小程序远山图和手账图，也都不叠白雾。原生直接用 `app/src/main/res/drawable-nodpi/home_window_light.webp` / `home_window_dark.webp`；RN 用同图副本 `rn/assets/home/window-light.webp` / `window-dark.webp`（750×1624，原样复制）。随 APK 打包，按 App 外观切换深浅。

矢量小图标(分区标题星星、下划线、收藏心、定位针)照原 svg 写进 `src/ui/miniArt.tsx`,不另存文件。
