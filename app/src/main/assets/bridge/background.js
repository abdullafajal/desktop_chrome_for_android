// Forwards chrome.debugger work from converted Chrome extensions to the app.
// The app checks that the sending extension asked for the "debugger" permission.
browser.runtime.onMessageExternal.addListener((message, sender) => {
  if (!message || message.__deskbridge !== 1) return undefined;
  return browser.runtime.sendNativeMessage("deskbrowser", Object.assign({}, message.payload, { sender: sender.id }));
});
