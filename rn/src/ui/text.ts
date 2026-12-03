/** 头像占位字:名字第一个字(含表情),没有名字用「晃」(同 Compose `Avatar` 的 name.take(1))。 */
export function avatarInitial(name: string | null | undefined): string {
  const t = (name ?? '').trim();
  return t ? Array.from(t)[0]! : '晃';
}
