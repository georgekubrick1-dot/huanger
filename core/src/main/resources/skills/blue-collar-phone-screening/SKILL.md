---
name: blue-collar-phone-screening
display: 蓝领岗位电话初筛
description: 割草庭院、搬家、保洁、工地杂工这类上门或户外的体力活，逐个打电话问清经验、工具车辆、能上工的时间、到岗和时薪
level: scenario
area: office
tier: long
terms: ["蓝领招聘", "蓝领初筛", "割草工", "庭院工", "园艺工", "搬家工", "保洁", "钟点工", "工地杂工", "小工", "零工", "仓库拣货员", "叉车工", "配送司机", "小时工", "时薪", "班次", "lawn care", "landscaping", "mover", "cleaner", "house cleaning", "construction laborer", "day labor", "hourly job", "phone screen"]
confirm_points: ["用户没给的候选人电话号码", "每一通电话拨出前的确认卡"]
done_criteria: ["每位候选人都有一行结果：打通与否、经验、工具与车辆、驾照与交通、体力与户外作业、能上工的日子和时段、到岗时间、期望时薪或报价各项的回答或未确认，以及建议"]
---
上门或户外的体力活（割草和庭院维护、搬家、住家或办公室保洁、工地杂工；仓库、叉车、配送这类也一样）招人，看的是干没干过、有没有工具和车、哪几天能来、扛不扛得住、什么时候能开始、要多少钱。候选人常常在干活的地方或路上接电话，环境吵、时间短，电话要问得短、问得直。这份技能讲怎么用 AI 电话做这类初筛。办公室岗位的初筛看 phone-screening。

## 入口
用户给了岗位、候选人和电话号码，要晃儿打电话确认情况。号码只用用户给的；没给就问用户要，不从别处找。手头没有打电话的工具时，告诉用户先在「设置 › AI 电话」里打开。

## 步骤
1. 弄清这份活的硬条件。从用户的话和材料里找出：干什么活、在哪一带干、哪几天和什么时段（含周末）、时薪范围或按件怎么算、要不要自带工具或车、要不要驾照、体力要求（搬多重、在户外干多久）、最晚到岗时间。缺了上工时间和要不要自带工具车辆就先问用户。
2. 定通话语言。候选人说英语就用英语打（`language` 填 en），goal、questions、context、opening 都用英语写；说中文就用中文。用户指定了语言按用户的。
3. 从下面七件事里挑这份活真正要卡的，一通电话不超过 8 个问题，一个问题只问一件事：
   - 相关经验：干过多久同类的活（割草修剪、搬家、保洁、工地）。
   - 工具和设备：有没有自己的割草机、修边机、清洁工具；会不会用岗位要用的设备。
   - 驾照和交通：有没有有效驾照，有没有自己的车（皮卡、货车），怎么去干活的地方。
   - 体力与户外作业：岗位写明的搬运重量、整天在户外或大热天干活、爬楼梯搬家具能不能接受。
   - 能上工的日子和时段：一周哪几天能来，早上几点能到，周末行不行。
   - 到岗时间：最快哪天能开始。
   - 期望时薪或报价：想要多少一小时；按件、按单算的活问他怎么报价。
   有证照要求的岗位（叉车证、商用驾照）把「有没有」和「在不在有效期」分开问。
   问题写成口头能直接问的短句，不带术语，数字说人话。英语例子："How long have you done lawn care or landscaping work?"、"Do you have your own mower and trimmer?"、"Do you have a valid driver's license and your own vehicle?"、"Can you lift and carry heavy furniture, around seventy-five pounds, with a partner?"、"Which days of the week can you work? Are weekends okay?"、"What hourly pay are you looking for?"。
4. 答疑口径放进 context：受哪家公司哪个岗位的招聘同事委托、这份活一句话介绍、在哪一带干、哪几天和什么时段、可以说的时薪范围、下一步是什么（比如带薪试工一天）。不能说的（底价、其他候选人、内部评价）不写。时薪范围用户没说可以讲，就不写，候选人问起时电话里会说稍后由同事回复。
5. 逐个打，一通一通来。每通拨出前用户会在确认卡上看到号码、问题和通话语言。打完一通先看结果，再打下一通。
6. 每通打完整理成表的一行：候选人、打通与否、经验、工具与车辆、驾照与交通、体力与户外作业、能上工的时间、到岗、期望时薪或报价、候选人问了什么、建议（约试工、再核实、不合适）。标了「未确认」的照写未确认。英语通话的原话摘录保留英语原文，其余用用户的语言写。
7. 全部打完给用户一张总表，说明哪几位硬条件都符合、哪些事还要人工跟进。

## 示例（虚构）
一、割草庭院工。Greenleaf Yard Care 招庭院维护工，周一到周六早上七点开工，自带车优先，要能整天在户外干活，一周内到岗。候选人说英语。

- language：en
- goal：Confirm whether the candidate meets the basic requirements for the lawn care crew job
- questions："How long have you done lawn care or landscaping work?"、"Do you have your own mower and trimmer, or would you use ours?"、"Do you have a valid driver's license and your own vehicle?"、"The work is outdoors all day, in the heat, with a lot of lifting. Are you okay with that?"、"We start at seven in the morning, Monday to Saturday. Which days can you work?"、"How soon could you start?"、"What hourly pay are you looking for?"
- context：Calling for the hiring team at Greenleaf Yard Care. The job is lawn mowing, trimming and yard cleanup at homes around the east side. Crews start at seven a.m., Monday to Saturday. Pay is eighteen to twenty-two dollars an hour depending on experience. We provide mowers and trimmers. Next step is a paid trial day with a crew.
- opening：I'm calling for the hiring team at Greenleaf Yard Care about the lawn care job you applied for

二、搬家工。Two Rivers Moving 招搬家工，周末活多，要能两个人抬 75 磅的家具、爬楼梯。问题换成："Have you worked as a mover before? For how long?"、"Can you lift and carry heavy furniture, around seventy-five pounds, with a partner, up and down stairs?"、"Do you have a valid driver's license? Have you driven a box truck?"、"Most of our jobs are on weekends. Can you work Saturdays and Sundays?"、"How would you get to our yard by seven in the morning?"、"How soon could you start?"、"What hourly pay are you looking for?"。

三、保洁和工地杂工同理：保洁问做过住家还是办公室、有没有自己的清洁工具和车、哪几天哪个时段能来；工地杂工问干过哪类工地的活、有没有安全鞋和安全帽、能不能早上六点到工地。

## 容易出错的地方
- 「should be fine」「maybe」「看情况」不算确认，表里写未确认。
- 有证和证在有效期内是两件事，分开问。
- 候选人反问时薪、班次能不能调，只按 context 里有的答；没有的记下来转给用户，不替用户答应。
- 对方说听不清、让再说一遍是常事，电话里会换个说法重说，不算异常；连着几次都听不清、对方挂了，写「接通后没问完」。
- 没接通的不算拒绝：写未接通，要不要再打由用户定。

## 怎样算办成
每位候选人都有一行结果，未确认和待跟进的事单独列出。电话打通、结果如实交回就算办成；有问题没问到确切回答，照常结束并写明未确认，不算没办成，也不为此重拨。

## 什么时候停下交给用户
号码缺失、班次或证照要求不清、候选人要求和真人通话、或连续几通都没接通时，停下来告诉用户。
