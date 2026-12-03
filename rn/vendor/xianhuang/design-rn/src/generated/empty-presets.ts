/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
export const emptyPresets = [
  {
    "id": "ScenicAllDone",
    "active": true,
    "kind": "end",
    "copy": {
      "title": "已展示全部景区",
      "description": "换个关键词，发现更多好去处吧～"
    },
    "renderMode": "footer",
    "code": {
      "assetId": "empty-scenic"
    }
  },
  {
    "id": "SearchEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "暂时没找到",
      "description": "换个关键词，也许会有惊喜～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-search"
    }
  },
  {
    "id": "ReviewEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "还没人留下评论",
      "description": "去过的话，来做第一个分享的人吧～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-review"
    }
  },
  {
    "id": "ShopEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "这附近暂时没找到",
      "description": "换个区域再找找～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-shop"
    }
  },
  {
    "id": "FoodEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "今天没搜到这一口",
      "description": "换个菜名试试看～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-food"
    }
  },
  {
    "id": "RouteEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "还没有合适的路线",
      "description": "让晃儿帮你重新规划一条～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-route"
    }
  },
  {
    "id": "PhotoGuideEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "暂时没找到摄影师",
      "description": "先看看附近适合拍照的地方吧～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-photo"
    }
  },
  {
    "id": "BuddyEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "暂时没遇到合拍的人",
      "description": "换一批再看看～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-buddy"
    }
  },
  {
    "id": "FavoritesEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "收藏夹还是空的",
      "description": "遇到喜欢的就先收起来～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-favorites"
    }
  },
  {
    "id": "HistoryEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "还没有逛过的痕迹",
      "description": "随便晃晃，说不定有惊喜"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-history"
    }
  },
  {
    "id": "MessagesEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "暂时没有新消息",
      "description": "去晃一圈，很快就热闹起来啦"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-messages"
    }
  },
  {
    "id": "LocationOff",
    "active": true,
    "kind": "permission",
    "copy": {
      "title": "不知道你在哪儿",
      "description": "开启定位，看看附近有什么好玩的"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-location"
    }
  },
  {
    "id": "NetworkError",
    "active": true,
    "kind": "error",
    "copy": {
      "title": "好像断线了",
      "description": "检查网络后再试一次吧～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-network"
    }
  },
  {
    "id": "PageLost",
    "active": true,
    "kind": "unavailable",
    "copy": {
      "title": "好像走错路了",
      "description": "回首页继续闲晃吧～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-page"
    }
  },
  {
    "id": "AchievementEmpty",
    "active": true,
    "kind": "empty",
    "copy": {
      "title": "第一枚成就还在路上",
      "description": "多晃几次就会解锁啦～"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-achievement"
    }
  },
  {
    "id": "CameraPermission",
    "active": true,
    "kind": "permission",
    "copy": {
      "title": "相机还没打开",
      "description": "开启权限，记录你的闲晃瞬间"
    },
    "renderMode": "module",
    "code": {
      "assetId": "empty-camera"
    }
  }
] as const;
export type EmptyPreset = typeof emptyPresets[number]["id"];
