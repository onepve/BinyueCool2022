// 【2026-12-21】诊断日志与行程日志共用同一条上传通道，底层（Java）只认两个全局回调名：
// window.onLogUploadProgress / window.onLogUploadFinished。两个界面各自直接往 window 上挂的话，
// 后挂的会把先挂的覆盖掉（诊断日志弹窗先挂、行程日志弹窗就收不到自己的结果）。
// 这里统一挂一次、按「谁发起的上传谁处理」分发，两边各自只认自己发起的那个。
const listeners = [];

export function addLogUploadListener(handler) {
  listeners.push(handler);
  return () => {
    const i = listeners.indexOf(handler);
    if (i >= 0) listeners.splice(i, 1);
  };
}

let installed = false;

export function installLogUploadDispatch() {
  if (installed) return;
  installed = true;
  window.onLogUploadProgress = (percent, upKb, totKb, text) => {
    listeners.forEach((h) => {
      try {
        h.onProgress && h.onProgress(percent, upKb, totKb, text);
      } catch (e) {}
    });
  };
  window.onLogUploadFinished = (res) => {
    listeners.forEach((h) => {
      try {
        h.onFinished && h.onFinished(res);
      } catch (e) {}
    });
  };
}