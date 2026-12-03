/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
// Generated from frozen design source. Values are RN density-independent units, never rpx.
function freeze<T>(value:T): Readonly<T> { if(value && typeof value === 'object') { Object.values(value).forEach(freeze); Object.freeze(value); } return value; }
export const tokens = freeze({
  "color": {
    "brand": "#FD6715",
    "send": "#FB8149",
    "ink": "#232323",
    "white": "#FFFFFF",
    "page": "#FAF6F0",
    "muted": "#656565",
    "placeholder": "#909090",
    "dark": "#404040",
    "subtle": "#C0C0C0",
    "border": "#E5E5E5",
    "tag": "#FFE8DA",
    "danger": "#FF3026",
    "success": "#52C41A"
  },
  "space": {
    "4": 4,
    "8": 8,
    "12": 12,
    "16": 16
  },
  "radius": {
    "4": 4,
    "8": 8,
    "12": 12,
    "full": 999
  },
  "typography": {
    "heading16": {
      "fontSize": 16,
      "lineHeight": 22,
      "fontWeight": "600",
      "letterSpacing": 0
    },
    "heading14": {
      "fontSize": 14,
      "lineHeight": 20,
      "fontWeight": "600",
      "letterSpacing": 0
    },
    "heading13": {
      "fontSize": 13,
      "lineHeight": 20,
      "fontWeight": "600",
      "letterSpacing": 0
    },
    "body13": {
      "fontSize": 13,
      "lineHeight": 20,
      "fontWeight": "400",
      "letterSpacing": 0
    },
    "heading12": {
      "fontSize": 12,
      "lineHeight": 18,
      "fontWeight": "600",
      "letterSpacing": 0
    },
    "body12": {
      "fontSize": 12,
      "lineHeight": 18,
      "fontWeight": "400",
      "letterSpacing": 0
    },
    "body11": {
      "fontSize": 11,
      "lineHeight": 16,
      "fontWeight": "400",
      "letterSpacing": 0
    },
    "emphasis10": {
      "fontSize": 10,
      "lineHeight": 14,
      "fontWeight": "500",
      "letterSpacing": 0
    },
    "body10": {
      "fontSize": 10,
      "lineHeight": 14,
      "fontWeight": "400",
      "letterSpacing": 0
    }
  },
  "opacity": {
    "pressed": 0.8,
    "disabled": 0.4
  },
  "layout": {
    "touchMin": 44,
    "pagePadding": 16,
    "sectionGap": 16,
    "listGap": 12,
    "navigationVisual": 28,
    "navigationIcon": 16,
    "navigationLabelWidth": 96,
    "navigationLabelHitWidth": 112,
    "buttonVisual": 37,
    "bottomBarVerticalPadding": 8,
    "tabVisual": 36
  }
} as const);
export type TextVariant = keyof typeof tokens.typography;
export type ColorKey = keyof typeof tokens.color;
