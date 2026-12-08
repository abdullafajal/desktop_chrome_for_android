package dev.deskbrowser.app.gecko;

import java.util.List;

import org.mozilla.geckoview.GeckoSession;

/**
 * GeckoView has changed the signature of onLocationChange over the years
 * (3 args, then an extra "hasUserGesture"). These methods are deliberately
 * written without @Override so the class compiles against any GeckoView
 * version: whichever overload the engine calls lands in {@link #onUrlChanged}.
 */
public abstract class NavigationAdapter implements GeckoSession.NavigationDelegate {

    protected abstract void onUrlChanged(GeckoSession session, String url);

    public void onLocationChange(GeckoSession session, String url,
            List<GeckoSession.PermissionDelegate.ContentPermission> perms) {
        onUrlChanged(session, url);
    }

    public void onLocationChange(GeckoSession session, String url,
            List<GeckoSession.PermissionDelegate.ContentPermission> perms, Boolean hasUserGesture) {
        onUrlChanged(session, url);
    }

    public void onLocationChange(GeckoSession session, String url,
            List<GeckoSession.PermissionDelegate.ContentPermission> perms, boolean hasUserGesture) {
        onUrlChanged(session, url);
    }
}
