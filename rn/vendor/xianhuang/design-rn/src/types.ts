/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
export type ControlState = 'default' | 'pressed' | 'loading' | 'disabled';
export function assertState(value: unknown): asserts value is ControlState {
  if (!['default', 'pressed', 'loading', 'disabled'].includes(String(value))) throw new TypeError('Unknown component state: ' + String(value));
}
export function assertKnownProps(value: object, allowed: readonly string[], name: string): void {
  for (const key of Object.keys(value)) {
    if (!allowed.includes(key)) throw new TypeError(`${name}: undeclared property "${key}"; use the documented API, not internal style overrides.`);
  }
}
export function requiredText(value: unknown, field: string): asserts value is string {
  if (typeof value !== 'string' || !value.trim()) throw new TypeError(`${field} must be a non-empty string`);
}
export function actionable(state: ControlState = 'default') { assertState(state); return state === 'default' || state === 'pressed'; }
export function assertEnum<T extends string>(value: unknown, allowed: readonly T[], name: string): asserts value is T {
  if (!allowed.includes(value as T)) throw new TypeError(`${name}: unsupported value ${String(value)}`);
}
