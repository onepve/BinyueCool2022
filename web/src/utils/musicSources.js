// 【2026-12-21】音源清单统一模型（自带 / 手动 两类同在一张清单里，只靠 source 区分）：
//   · 自带音源：助手自动扫出来的音乐软件（AppCatalog.getInstalledMusicApps 那套规则 + 手机蓝牙）；
//   · 手动添加：车主在「选择音源」里自己勾的，不受扫描规则和系统应用黑名单限制。
// 车主取消勾选自带音源时记进 hidden 清单，下次重扫不会又冒出来；手动添加的单独存一份。
export const MUSIC_MANUAL_KEY = 'music_apps_manual_list';
export const MUSIC_HIDDEN_KEY = 'music_apps_hidden_auto';
export const BLUETOOTH_PKG = 'com.android.bluetooth';

export function readManualList() {
  try {
    const raw = localStorage.getItem(MUSIC_MANUAL_KEY);
    const arr = raw ? JSON.parse(raw) : [];
    if (!Array.isArray(arr)) return [];
    return arr.filter((x) => x && x.pkg).map((x) => ({ pkg: x.pkg, name: x.name || x.pkg }));
  } catch (e) {
    return [];
  }
}

export function readHiddenList() {
  try {
    const raw = localStorage.getItem(MUSIC_HIDDEN_KEY);
    const arr = raw ? JSON.parse(raw) : [];
    return Array.isArray(arr) ? arr.filter((x) => typeof x === 'string' && x) : [];
  } catch (e) {
    return [];
  }
}

export function writeManualList(list) {
  try {
    localStorage.setItem(MUSIC_MANUAL_KEY, JSON.stringify(list || []));
  } catch (e) {}
}

export function writeHiddenList(list) {
  try {
    localStorage.setItem(MUSIC_HIDDEN_KEY, JSON.stringify(list || []));
  } catch (e) {}
}

// 自动扫描结果里的系统壳子（桌面、设置、输入法这些）过滤掉；手动勾的不过这道滤
export function isSystemShellPkg(p) {
  if (!p) return true;
  const low = String(p).toLowerCase().trim();
  return (
    low === 'android' ||
    (low.startsWith('com.android.') && low !== BLUETOOTH_PKG) ||
    low.startsWith('com.google.') ||
    low.includes('launcher') ||
    low.includes('settings') ||
    low.includes('inputmethod')
  );
}

export function notifySourcesChanged() {
  try {
    window.dispatchEvent(new CustomEvent('music-sources-updated'));
  } catch (e) {}
}

// 把某个应用加入/移出音源清单，返回更新后的两份存储
export function setSourceIncluded(app, include, isAuto) {
  let manual = readManualList();
  let hidden = readHiddenList();
  const pkg = app && app.pkg;
  if (!pkg) return { manual, hidden };

  if (include) {
    if (isAuto) {
      hidden = hidden.filter((p) => p !== pkg);
    } else if (!manual.some((x) => x.pkg === pkg)) {
      manual = [...manual, { pkg, name: app.name || pkg }];
    }
  } else {
    if (isAuto) {
      if (!hidden.includes(pkg)) hidden = [...hidden, pkg];
      manual = manual.filter((x) => x.pkg !== pkg);
    } else {
      manual = manual.filter((x) => x.pkg !== pkg);
    }
  }
  writeManualList(manual);
  writeHiddenList(hidden);
  return { manual, hidden };
}
