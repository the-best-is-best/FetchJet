import android.net.Uri;
import android.webkit.PermissionRequest;
import com.michelle.raouf.fetch_jet.core.network.BrowserCapability;
import com.michelle.raouf.fetch_jet.core.network.BrowserSiteAccess;
import com.michelle.raouf.fetch_jet.ui.BrowserSitePermissions_androidKt;
import java.util.Arrays;

class PermissionAdapterCheck extends PermissionRequest {
    static final String live = "https://example.invalid/check";
    static final BrowserSiteAccess page = new BrowserSiteAccess("https://example.invalid:443", live::equals);
    String[] resources;
    String[] accepted;
    int calls;

    public Uri getOrigin() { return Uri.parse("https://example.invalid/"); }
    public String[] getResources() { return resources; }
    public void grant(String[] granted) { calls++; accepted = granted; }
    public void deny() { calls++; }

    static void check(boolean system, boolean expected, String... resources) {
        var request = new PermissionAdapterCheck();
        request.resources = resources;
        BrowserSitePermissions_androidKt.answer(request,
            (origin, types) -> page.handle(origin, live, types, system));
        if (request.calls != 1 || (expected ? !Arrays.equals(request.accepted, resources) : request.accepted != null)) {
            throw new AssertionError(Arrays.toString(resources));
        }
    }

    public static void main(String[] args) {
        check(true, false, RESOURCE_VIDEO_CAPTURE);
        page.allow(BrowserCapability.CAMERA, live, true);
        check(false, false, RESOURCE_VIDEO_CAPTURE);
        check(true, true, RESOURCE_VIDEO_CAPTURE);
        check(true, false, RESOURCE_AUDIO_CAPTURE);
        check(true, false, RESOURCE_VIDEO_CAPTURE, RESOURCE_AUDIO_CAPTURE);
        page.allow(BrowserCapability.MICROPHONE, live, true);
        check(true, true, RESOURCE_AUDIO_CAPTURE);
        check(true, true, RESOURCE_VIDEO_CAPTURE, RESOURCE_AUDIO_CAPTURE);
        check(true, false, RESOURCE_VIDEO_CAPTURE, RESOURCE_MIDI_SYSEX);
        check(true, false, RESOURCE_PROTECTED_MEDIA_ID);
        check(true, false, "future");
        check(true, false);
        check(true, false, RESOURCE_AUDIO_CAPTURE, RESOURCE_AUDIO_CAPTURE);
        page.revoke();
        check(true, false, RESOURCE_VIDEO_CAPTURE);
        System.out.println("13 permission adapter checks passed");
    }
}
