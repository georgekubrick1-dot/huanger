package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.cap.phone.shell.AsciiTextKeys

/**
 * 输入框「替换 / 追加」写入的顺序编排(纯逻辑,不直接调 Android API):
 *
 * 1. 先试 `ACTION_SET_TEXT` 直接覆盖(仅 `replace = true` 且节点支持、不在前台/网页强粘贴模式时由上层尝试;
 *    对 `pasteUnseen` 中可见焦点节点也同样先试直接覆盖并读回核实)。
 * 2. 直接覆盖不支持或读回不一致时,按顺序回退:
 *    a. 焦点节点支持 `ACTION_SET_SELECTION` 且能全选已有内容(长度 > 0)时,全选后输入/粘贴;
 *    b. 否则(无可见焦点节点、不报文本长度、或 `ACTION_SET_SELECTION` 返回 false)用按键 `Ctrl+A` + `KEYCODE_DEL` 清空旧内容,再输入/粘贴。
 * 3. `replace = false` 时不做全选或清空,直接在光标处输入/粘贴。
 */
internal object ReplaceInputSequence {

    /**
     * 执行一次「必要时先替换清旧内容、再把剪贴板粘贴进去」的步骤,返回 [AsciiTextKeys] 三态。
     *
     * @param replace 为 true 时先清掉框里可能残留的旧草稿;为 false 时直接粘贴追加。
     * @param trySelectAll 尝试对焦点节点执行 `ACTION_SET_SELECTION(0, len)`(节点不可用、无文本长度或不支持时返回 false)。
     * @param ctrlSelectAll 发送 `Ctrl+A` 全选快捷键,返回 [AsciiTextKeys] 三态。
     * @param deleteKey 发送 `KEYCODE_DEL` 删除选中内容,成功返回 true。
     * @param paste 执行粘贴(`ACTION_PASTE` 或 `Ctrl+V`),返回 [AsciiTextKeys] 三态。
     */
    inline fun prepareAndPaste(
        replace: Boolean,
        trySelectAll: () -> Boolean,
        ctrlSelectAll: () -> Int,
        deleteKey: () -> Boolean,
        paste: () -> Int,
    ): Int {
        if (replace && !trySelectAll()) {
            when (val selected = ctrlSelectAll()) {
                AsciiTextKeys.NOT_SENT, AsciiTextKeys.UNCONFIRMED -> return selected
            }
            if (!deleteKey()) return AsciiTextKeys.UNCONFIRMED
        }
        return paste()
    }

    /**
     * 清空输入框:先试焦点节点 `ACTION_SET_SELECTION` 全选,不行回退 `Ctrl+A`,随后发 `KEYCODE_DEL`。
     */
    inline fun selectAllAndDelete(
        trySelectAll: () -> Boolean,
        ctrlSelectAll: () -> Int,
        deleteKey: () -> Boolean,
    ): Int {
        if (!trySelectAll()) {
            when (val selected = ctrlSelectAll()) {
                AsciiTextKeys.NOT_SENT, AsciiTextKeys.UNCONFIRMED -> return selected
            }
        }
        return if (deleteKey()) AsciiTextKeys.DISPATCHED else AsciiTextKeys.UNCONFIRMED
    }
}
