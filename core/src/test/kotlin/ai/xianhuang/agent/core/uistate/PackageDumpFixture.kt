package ai.xianhuang.agent.core.uistate

/** dumpsys package 的金样和对它跑 [PackageDumpQuery] 那条 grep 的模拟。 */
object PackageDumpFixture {
    /** 0.6.14 RC0 荣耀 X60 GT 上 `dumpsys package com.baidu.BaiduMap` 的完整输出(210,032 字节,FINE/COARSE 均 granted=true)。 */
    val honorBaiduMap: String by lazy {
        PackageDumpFixture::class.java.getResource("/dumpsys/honor-x60gt-baidumap.txt")!!.readText()
    }

    /** 模拟 shell:`dumpsys package X | grep -E '<re>'` 按行过滤 [dump];别的 dumpsys 写法原样返回。 */
    fun shell(command: String, dump: String): String {
        val re = Regex("\\| grep -E '(.*)'$").find(command)?.groupValues?.get(1) ?: return dump
        val pattern = Regex(re)
        return dump.lines().filter { pattern.containsMatchIn(it) }.joinToString("\n")
    }
}
