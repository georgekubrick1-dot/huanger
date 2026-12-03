module.exports = {
  presets: ['module:@react-native/babel-preset'],
  // reanimated 4 的 worklet 编译插件必须放最后
  plugins: ['react-native-worklets/plugin'],
};
