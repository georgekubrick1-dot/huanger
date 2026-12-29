package ai.xianhuang.agent.shell;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.ParcelFileDescriptor;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Surface;
import ai.xianhuang.agent.shell.IInputDispatchCheck;

// 运行在 shell 身份(uid 2000)进程里的常驻服务:经无线调试拉起的内置助手。
interface IHuangerShell {
    int createDisplay(in Surface surface, int width, int height, int dpi) = 1;
    void releaseDisplay(int displayId) = 2;
    // 0=已启动 1=用户正在主屏使用该 App(不启动,不打扰主屏) 2=没有可启动的入口 3=出错
    int startApp(int displayId, String packageName) = 3;
    int topTaskId(int displayId) = 4;
    boolean moveTask(int taskId, int displayId) = 5;
    boolean injectKey(int displayId, int keyCode) = 6;
    boolean injectTap(int displayId, int x, int y) = 7;
    boolean setAudioMuted(String packageName, boolean muted) = 8;
    // 冷启动:先结束该 App 的进程再启动;返回值同 startApp,用户正在主屏使用时不结束、返回 1;
    // App 在 Huanger 的屏以外还有任务时不结束,改为普通启动并返回 4
    int restartApp(int displayId, String packageName) = 9;
    // 该包当前的 PLAY_AUDIO 模式(allow/ignore/default…);读不到返回 null
    String getAudioMode(String packageName) = 10;
    // 把 PLAY_AUDIO 设回指定模式;用于 Huanger 异常退出后按持久化记录恢复
    boolean setAudioMode(String packageName, String mode) = 11;
    // 任务所在的屏;任务已不存在返回 -1
    int displayOfTask(int taskId) = 12;
    // 任务最上面页面所属的包;任务不存在返回 null
    String packageOfTask(int taskId) = 13;
    // 以 shell 身份把剪贴板设成这段纯文字(不弹系统的「已复制」浮层),供粘贴到只认真实输入的编辑区。
    // 内容标为敏感(API 33+)。第一次设置前记下原剪贴板;读不到原剪贴板时不动它。返回 0=已设置 1=读不到原剪贴板(未改动) 2=出错
    int setClipText(String text) = 14;
    // 还原 setClipText 之前的剪贴板(原先为空则清空);已被用户换掉时不动并视为完成,此刻读不到则保留记录、返回 false 待下次再还原
    boolean restoreClip() = 15;
    // 打开链接或安卓设置页(action 为空时按 VIEW 打开 uri;packageName 限定由哪个 App 打开)。
    // 返回值同 startApp,另有 5=没有 App 能打开 6=链接不允许;解析出的 App 在主屏有任务时不启动、返回 1
    int startView(int displayId, String action, String uri, String packageName) = 17;
    // 该包的任务所在的 Huanger 虚拟屏(并行任务查冲突用);不在 Huanger 的任何一块屏上返回 -1
    int displayOfPackage(String packageName) = 18;
    // setClipText 之前用户剪贴板的文字(原先为空或不是文字时为空串);没有待还原的返回 null。供 Huanger 加密留底,进程被杀后还原
    String savedClipText() = 19;
    // 剪贴板仍是 Huanger 放进去的 ours 时,换回用户原来的文字 original(空串则清空);已被用户换掉时不动
    // 已还原、用户已换掉或已不需要还原返回 true;此刻读不到或写入失败返回 false,调用方保留加密留底
    boolean restoreClipText(String original, String ours) = 20;
    // 服务所在进程的 [uid, pid];Huanger 收下内置助手的 Binder 前据此确认它就在来交接的那个进程里
    int[] identity() = 21;
    // 撤掉 Huanger 这次绑定留下的改动(还原剪贴板、解除静音、释放所有虚拟屏),进程不退出;内置助手解绑时用
    void releaseAll() = 22;
    // 以 shell 身份连 Huanger 自己 WebView 的调试套接字(抽象名 webview_devtools_remote_<pid>,pid 须是 Huanger 的进程),
    // 把连好的套接字交回;名字不合规矩或连不上返回 null。Huanger 自己直连被系统拦下时用
    ParcelFileDescriptor openDevtoolsSocket(String name) = 23;
    // 在本任务已建好的虚拟屏上下文中，以 shell 身份执行命令；返回 exitCode 和 output。
    Bundle runSystemCommand(int displayId, String command) = 24;
    // 当前虚拟屏最上面 Activity 的完整类名；没有任务时返回 null。
    String topActivity(int displayId) = 25;
    // 往这块屏发 Ctrl+键(只放行 A 全选、V 粘贴):0=按下未投递 1=完整按键已投递 2=可能只投递了一部分
    int injectCtrlKey(int displayId, int keyCode) = 26;
    // `pm list users` 的原样输出;出错为 null
    String listUsers() = 27;
    // `pm list packages --user <userId>` 的原样输出;出错为 null
    String listPackages(int userId) = 28;
    // 该包是系统自带的(含更新过的系统 App);查不到返回 false
    boolean isSystemPackage(String packageName) = 29;
    // 把一段文字分享给该包(ACTION_SEND text/plain,EXTRA_TEXT),启动到这块屏;返回值同 startApp,另有 5=该包没有收文字分享的页面;
    // 该包在主屏有任务时不启动、返回 1
    int startShare(int displayId, String packageName, String text) = 30;
    // 从现在起盯着主屏 windowMs:这段时间里主屏最上面换了的任务都记下(见 mainArrivals);返回此刻主屏最上面的任务,没有为 -1。
    // Agent 每个动作之前调:App 不从自己在 Huanger 屏上的页面、而是从后台打开另一个 App 时,系统把它放到主屏,Huanger 据此认出、挪回来
    int watchMainScreen(int windowMs) = 31;
    // sinceUptimeMs(SystemClock.uptimeMillis)之后主屏冒到最上面的任务,先后排;字段见 MainScreenWatch.toBundle。出错为 null
    Bundle mainArrivals(long sinceUptimeMs) = 32;
    // 任务所属的用户(分身、工作资料是别的用户);任务不存在返回 -1
    int userOfTask(int taskId) = 33;
    // 在 Huanger 自己的屏上按一根手指的一笔触摸:times[i] 毫秒(相对按下)时手指在 (xs[i], ys[i]);第一个点按下,最后一个点抬起。
    // 按时间逐个注入,注完才返回(至多约 10 秒);不是 Huanger 的屏、参数不对或按下没注入成功返回 false
    boolean injectStroke(int displayId, in int[] xs, in int[] ys, in long[] times) = 34;
    // 系统动作(设闹钟、计时器、打开闹钟列表、打开预填的新日程,见 SystemIntents;别的 intent 一律不启动),启动到这块屏。
    // 先以 shell 身份启动;接手的页面要求 Huanger 有的权限(如设闹钟)而 shell 没有时,改为发出 Huanger 做好的 asHuanger(以 Huanger 的身份启动、
    // 屏仍是这块)。返回值同 startView:5=没有页面接,6=不在放行之列;接手的 App 在主屏有任务时不启动、返回 1
    int startSystemAction(int displayId, in Intent intent, in PendingIntent asHuanger) = 35;
    // 以 shell 身份跑一条设置用的命令(授权、无障碍列表等;和经已配对的无线调试跑一样),不限于某块屏;返回 exitCode 和 output。
    // 助手是电脑经 USB 起的、没配对过无线调试时,Huanger 的这类命令只能经这里
    Bundle runCommand(String command) = 36;
    // Huanger 的进程被杀后助手要不要把它拉起来(RestoreWish.flags:1=拉起来 2=拉起来前写回无障碍服务)。
    // 助手读不到 Huanger 的设置,只记最后交来的这一份;Huanger 每次交接后和心愿变了时都交一次
    void setRestoreWish(int flags) = 37;
    // 能打开里面 App 的那几份别的用户(分身、工作资料一类;规则见 AppCopies):users=int[] 编号,summary=给诊断信息的一行
    // (编号、标记、类型、资料组,不含名字和装了什么);读不到用户为 null
    Bundle appCopyUsers() = 38;
    // 在另一份用户 userId 里打开该包,启动到这块屏;只认 appCopyUsers 列出的那几份,别的返回 8。返回值同 startApp / restartApp。
    // 主屏、Huanger 另一块屏上的占用只看这一份(包名 + 用户):用户在主屏用着本来那份时不挡这一份,反过来也一样。
    // cold 时只结束这份用户里的进程,另一份不动;userId 是 Huanger 自己的用户时等同 startApp / restartApp
    int startAppInUser(int displayId, String packageName, int userId, boolean cold) = 39;
    // 该包在 userId 那份用户里的任务所在的 Huanger 虚拟屏;不在 Huanger 的任何一块屏上返回 -1
    int displayOfPackageInUser(String packageName, int userId) = 40;

    // 主屏设备准备,与虚拟屏按键白名单分开;凭据只经 Binder 传入,不经 shell 命令行。
    boolean wakeDevice() = 41;
    boolean dismissDeviceKeyguard() = 42;
    boolean enterDeviceCredential(int kind, in byte[] credential) = 43;

    // 同 getAudioMode / setAudioMuted / setAudioMode,作用在 userId 那份用户里的那份(分身、工作资料);
    // userId 是 Huanger 自己的用户时等同原来的几个。PLAY_AUDIO 按包 + 用户分开设,两份互不影响
    String getAudioModeInUser(String packageName, int userId) = 44;
    boolean setAudioMutedInUser(String packageName, int userId, boolean muted) = 45;
    boolean setAudioModeInUser(String packageName, int userId, String mode) = 46;
    // 该包(userId 那份)在主屏上有看得见的任务,即用户正在主屏用它;看不清主屏时返回 true
    boolean visibleOnMainScreen(String packageName, int userId) = 47;

    // 任务结束:按规则处理这块屏上的 App(见 AppsAfterTask),再释放这块屏。留下的挪到主屏、排在最后面(不到用户眼前),
    // 正在出声的和 close 里的随屏关掉。keep / close 是模型标过的键(包名,另一份为 包名@用户)。
    // 返回 AppsAfterTask.KEY_* :kept=留下的键,closed=关掉的「键:原因」,note=挪不了时的一句原因(可为空)。不是 Huanger 的屏为 null
    Bundle finishDisplay(int displayId, in String[] keep, in String[] close) = 48;

    // 用户在小窗里亲手操作虚拟屏:逐个事件转发一根手指(action 为 MotionEvent 的 DOWN/MOVE/UP/CANCEL),异步注入不等处理完,跟手。
    // 只发到 Huanger 自己的屏;不是 Huanger 的屏或注入失败返回 false
    boolean injectMotion(int displayId, int action, float x, float y, long downTime, long eventTime) = 49;
    // 用户接管期间输入法弹在主屏(onMain=true,输入仍进虚拟屏的焦点);交还后回到虚拟屏本地
    boolean setImeOnMain(int displayId, boolean onMain) = 50;

    // 只在 Huanger 的虚拟屏、指定的最前面任务里,把可打印 ASCII 作为键盘事件输入;不发送控制字符
    // 0=未发送 1=全部事件已投递 2=投递不确定(可能只输入了前缀)
    int injectAsciiText(int displayId, int taskId, String packageName, String text) = 51;

    // 这个任务里各页面是谁开的、什么时候建起来的(读 dumpsys activity activities,见 TaskSources),最上面的在前:
    // from=String[] 开它的包(读不到为 null),at=long[] 建起来的时刻 uptimeMillis(读不到为 -1)。任务找不到或出错为 null
    Bundle taskSources(int taskId) = 52;

    // 用户在小窗里亲手操作 displayId 开始:换到能成为最上层焦点屏的接管屏(画面仍画到原来的 Surface,任务挪过去),
    // 输入法弹到主屏。返回此后触摸、读屏用的屏号(不需要换屏时就是 displayId);失败 -1。已在接管中返回同一块
    int beginTakeover(int displayId) = 53;
    // 亲手操作结束:焦点还给主屏、任务挪回原屏、放掉接管屏、输入法策略还原。可重复调;没在接管也把焦点还给主屏
    boolean endTakeover(int displayId) = 54;
    // 主屏重新成为最上层焦点屏;失败返回 false
    boolean focusMainDisplay() = 55;
    // 输入法和 displayId 上的窗口:2 = 连着它而且键盘显示着,1 = 连着它、键盘还没显示,0 = 没连着它(读 dumpsys input_method);读不到 -1
    int imeStateFor(int displayId) = 56;
    // 兜底:接管中点了 displayId 上 (x,y) 的输入框键盘弹不出:把它最上面的任务挪到主屏、在主屏同一位置再点一下(主屏是焦点屏,键盘弹得出)。
    // 返回挪过去的任务号,失败 -1
    // force:不再看键盘是不是刚好出来了(测试用)
    int moveToMainForTyping(int displayId, float x, float y, boolean force) = 58;
    // 接管中键盘弹不出、App 挪到主屏打字之后交回:收起主屏键盘、任务挪回 displayId 的内容屏、焦点还给主屏
    boolean returnFromMain(int displayId, int taskId) = 57;
    // 这个包(Huanger 所在用户里的那份)在哪些屏上有任务:[任务号, 屏号, 任务号, 屏号, …](接管屏照实报,不算回原屏)。
    // 运行记录里的 task_moved 用:打开前后对一下,看出它是从哪块屏挪过来的。出错为 null
    int[] tasksOfPackage(String packageName) = 59;
    // displayId(Huanger 自己的屏或接管屏)上的任务号,最上面的在前;不是自己的屏或出错为 null。换屏(出不了帧时重建)时按它挪
    int[] tasksOnDisplay(int displayId) = 60;
    // 同 beginTakeover,但接管屏画到调用方另给的 surface 上,原屏的 Surface 不动(有的机器上 Surface 换了生产方就不再出帧,
    // 联想 TB 安卓 16 实测)。交回时只放掉接管屏。旧助手没有这个方法时调用方收到 0 或异常,退回 beginTakeover
    int beginTakeoverOn(int displayId, in Surface surface) = 61;

    // Agent-only guarded input; legacy/manual takeover entry points remain unchanged.
    // request contains kind and existing input arguments. No fallback to an old helper on failure.
    Bundle dispatchCheckedInput(in Bundle request, IInputDispatchCheck check) = 62;

    // 明确开启前台模式的任务独占主屏；owner 死亡后自动撤销，不创建副屏。
    boolean beginForegroundControl(IBinder owner) = 63;
    void endForegroundControl(IBinder owner) = 64;

    // 「高级 › 副屏输入方式:UHID(实验)」:on=false 关掉并销毁全部 huanger-uhid 设备;on=true 先检查能否打开 /dev/uhid(只开即关,不建设备),
    // 之后只在普通注入被系统拒绝时,给新建的可信独立焦点副屏建 UHID 笔/键盘。返回 1=已开 2=已关 3=系统版本不支持 4=不是 shell 身份
    // 5=没有 /dev/uhid 6=打不开 /dev/uhid(没有 uhid 组、SELinux 拒绝);旧助手没有这个方法时读回 0
    int setUhidInput(boolean on) = 65;
    // 诊断:enabled、injectDenied、displays(此刻建了 UHID 设备的屏号)
    Bundle uhidInputState() = 66;

    // 把 displayId(Huanger 自己的屏)上的任务 taskId 放到这块屏最上面,不挪屏、不重新打开。只认已经在这块屏上的任务;
    // 挪回主屏旧任务后让这次打开的目标任务回到顶上用。做到了为 true;旧助手没有这个方法时调用方读回 false 或异常
    boolean raiseTask(int displayId, int taskId) = 67;

    // 最近一次按键注入(injectKey、injectCtrlKey、injectAsciiText 等)的结果,取值见 core 的 KeyInjection:
    // 0=还没注入过 1=投递成功 2=被系统以缺 INJECT_EVENTS 拒绝 3=还没注入过、但助手没有 INJECT_EVENTS。只用于报告原因
    int keyInjectState() = 68;

    // system_app_storage 工具用,只读:这个包(Huanger 所在用户里的那份)的存储占用,按系统的存储统计。
    // app/data/cache=long 字节(data 已含 cache),system=boolean 系统自带。没查到时只有 error=String:异常类名
    // (SecurityException 表示系统不让读),unavailable 表示助手拿不到存储统计服务。旧助手没有这个方法时调用方读回 null 或异常
    Bundle packageStorage(String packageName) = 69;
    // 这个包的应用名;查不到为 null
    String packageLabel(String packageName) = 70;

    // phone_home_screen 工具用(编辑桌面):往主屏(0 号屏)注入一次 HOME 键,回到用户的桌面。只在 owner 正是当前持有前台模式
    // (beginForegroundControl)的那个任务时才做,别的一律 false、什么都不注入。HOME 不在 press_key 的白名单里,
    // injectKey 照旧不放行,这里是唯一的通道。旧助手没有这个方法时调用方读回 false 或异常
    boolean goHome(IBinder owner) = 71;

    // AI 电话(运营商通话的上下行音频,只有 shell 身份 uid 2000 拿得到)。mode:0=自动 1=直连(VOICE_DOWNLINK 录 + 电话上行设备播)
    // 2=重定向(安卓 13+ 的通话重定向)。旧助手没有这几个方法,调用方一律 runCatching 并在准备阶段确保助手按新 APK 重拉。
    // 只读探测:uid、sdk、direct、redirect、telephonyRx、telephonyTx、ready、verified、reason
    Bundle probeCallAudio(int mode) = 72;
    // 打开通话音频:ready=true 时带 downlink(可读,captureRate=16000)、uplink(可写,playRate=24000)两个管道;
    // 否则 errorCode/reason。owner 是 App 侧的 Binder,App 死了自动停
    Bundle openCallAudio(int mode, IBinder owner) = 73;
    void stopCallAudio(IBinder owner) = 74;
    // 丢掉还没播出去的上行(打断用);没有这通时为 false
    boolean flushCallAudio(IBinder owner) = 75;
    // 只有计数(收发字节、播放头等),用来判单向音频
    Bundle callAudioStats(IBinder owner) = 76;

    // 沿用早先定下的销毁事务号;AIDL 要求要么全部方法编号要么都不编号
    void destroy() = 16777114;
}
