// 安卓宿主不在 rn/android,而是仓库根下的 :app(brownfield)。自动链接据此生成 PackageList 与 C++ 入口。
module.exports = {
  project: {
    android: {
      sourceDir: '..',
      appName: 'app',
      packageName: 'ai.xianhuang.agent',
    },
  },
};
