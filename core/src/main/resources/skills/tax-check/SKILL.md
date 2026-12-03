---
name: tax-check
display: 个税查询
description: 查收入纳税明细、专项附加扣除
level: scenario
area: finance
tier: mid
terms: ["个税", "纳税", "退税", "专项附加", "个税 App", "退税了吗", "年度汇算", "扣税"]
uses: ["read-details"]
confirm_points: ["用户只让查时,是否正式申报"]
done_criteria: ["写明所查年份的收入与已缴税额"]
---
## 步骤
1. 登录要人脸或验证码时交给用户;读收入纳税明细和专项附加扣除。
2. 用户要申报的,按页面逐项核对后提交。

## 确认点(停下来问用户)
- 用户只让查时,是否正式申报

## 完成标准(停下前逐条核对)
- 写明所查年份的收入与已缴税额

## 用到的通用能力
read-details(已随本技能加载)。
