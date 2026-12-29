package ai.xianhuang.agent.shell;

// Per-call, synchronous final check. No stored grant; failure/death denies the next input event.
interface IInputDispatchCheck {
    boolean permitsNextEvent();
}
