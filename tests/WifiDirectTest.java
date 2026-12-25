import com.walibra.local.WifiDirect;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Host-side tests for WifiDirect's pure logic (permission choice, group
 * role/address selection, peer normalization, Arabic messages). The
 * WifiP2pManager calls themselves need a real phone and are not covered
 * here; no Android method is invoked, android.jar is only needed on the
 * classpath because WifiDirect references Android types.
 *
 * Run:
 *   javac -encoding UTF-8 -cp "$ANDROID_HOME/platforms/android-34/android.jar" \
 *     -d build/test-classes \
 *     app/src/main/java/com/walibra/local/WifiDirect.java tests/WifiDirectTest.java
 *   java -cp "build/test-classes:$ANDROID_HOME/platforms/android-34/android.jar" \
 *     WifiDirectTest
 */
public class WifiDirectTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAILED: " + name);
        passed++;
        System.out.println("ok - " + name);
    }

    // WifiP2pDevice status values (duplicated so the test stays readable).
    private static final int CONNECTED = 0, INVITED = 1, FAILED = 2,
            AVAILABLE = 3, UNAVAILABLE = 4;

    public static void main(String[] args) {
        // Permission split at API 33.
        check("API 26 needs fine location",
                WifiDirect.requiredPermissionForSdk(26)
                        .equals("android.permission.ACCESS_FINE_LOCATION"));
        check("API 32 needs fine location",
                WifiDirect.requiredPermissionForSdk(32)
                        .equals("android.permission.ACCESS_FINE_LOCATION"));
        check("API 33 needs nearby wifi devices",
                WifiDirect.requiredPermissionForSdk(33)
                        .equals("android.permission.NEARBY_WIFI_DEVICES"));
        check("API 34 needs nearby wifi devices",
                WifiDirect.requiredPermissionForSdk(34)
                        .equals("android.permission.NEARBY_WIFI_DEVICES"));
        check("rationales are non-empty Arabic and differ by era",
                !WifiDirect.permissionRationaleAr(32).isEmpty()
                        && !WifiDirect.permissionRationaleAr(33).isEmpty()
                        && !WifiDirect.permissionRationaleAr(32)
                                .equals(WifiDirect.permissionRationaleAr(33)));

        // Group-owner intent clamping (0 = prefer client, 15 = prefer owner).
        check("intent clamped low", WifiDirect.clampGroupOwnerIntent(-3) == 0);
        check("intent clamped high", WifiDirect.clampGroupOwnerIntent(99) == 15);
        check("intent kept in range", WifiDirect.clampGroupOwnerIntent(0) == 0
                && WifiDirect.clampGroupOwnerIntent(7) == 7
                && WifiDirect.clampGroupOwnerIntent(15) == 15);

        // Role / socket-direction selection from group data.
        check("no group -> NONE",
                WifiDirect.roleOf(false, false) == WifiDirect.GroupRole.NONE
                        && WifiDirect.roleOf(false, true) == WifiDirect.GroupRole.NONE);
        check("formed owner -> OWNER",
                WifiDirect.roleOf(true, true) == WifiDirect.GroupRole.OWNER);
        check("formed client -> CLIENT",
                WifiDirect.roleOf(true, false) == WifiDirect.GroupRole.CLIENT);
        check("owner listens, client does not",
                WifiDirect.shouldListen(true, true)
                        && !WifiDirect.shouldListen(true, false)
                        && !WifiDirect.shouldListen(false, true));

        // Client dials the group owner; owner dials nobody.
        check("client dials group owner host",
                "192.168.49.1".equals(
                        WifiDirect.clientConnectHost(true, false, "192.168.49.1")));
        check("owner has no dial target",
                WifiDirect.clientConnectHost(true, true, "192.168.49.1") == null);
        check("no group has no dial target",
                WifiDirect.clientConnectHost(false, false, "192.168.49.1") == null);
        check("unsettled owner address has no dial target",
                WifiDirect.clientConnectHost(true, false, null) == null
                        && WifiDirect.clientConnectHost(true, false, "") == null
                        && WifiDirect.clientConnectHost(true, false, "0.0.0.0") == null);

        // IPv4 validation.
        check("typical group owner address usable",
                WifiDirect.isUsableIpv4("192.168.49.1"));
        check("edge octets usable", WifiDirect.isUsableIpv4("255.255.255.255")
                && WifiDirect.isUsableIpv4("10.0.0.2"));
        check("bad ipv4 rejected",
                !WifiDirect.isUsableIpv4(null) && !WifiDirect.isUsableIpv4("")
                        && !WifiDirect.isUsableIpv4("192.168.49")
                        && !WifiDirect.isUsableIpv4("192.168.49.1.5")
                        && !WifiDirect.isUsableIpv4("192.168.49.256")
                        && !WifiDirect.isUsableIpv4("192.168.49.-1")
                        && !WifiDirect.isUsableIpv4("192.168.49.a")
                        && !WifiDirect.isUsableIpv4("192.168.049.1")
                        && !WifiDirect.isUsableIpv4("0.0.0.0"));

        // Device (MAC) address validation.
        check("valid device address",
                WifiDirect.isValidDeviceAddress("aa:bb:cc:dd:ee:ff")
                        && WifiDirect.isValidDeviceAddress("AA:BB:CC:DD:EE:FF"));
        check("bad device address rejected",
                !WifiDirect.isValidDeviceAddress(null)
                        && !WifiDirect.isValidDeviceAddress("")
                        && !WifiDirect.isValidDeviceAddress("aa:bb:cc:dd:ee")
                        && !WifiDirect.isValidDeviceAddress("aa:bb:cc:dd:ee:ff:00")
                        && !WifiDirect.isValidDeviceAddress("zz:bb:cc:dd:ee:ff")
                        && !WifiDirect.isValidDeviceAddress("a:b:c:d:e:f"));

        // GroupState value object: normalization and transitions.
        WifiDirect.GroupState none = WifiDirect.GroupState.none();
        check("none state has no role/host",
                !none.groupFormed && none.role() == WifiDirect.GroupRole.NONE
                        && none.groupOwnerHost == null
                        && none.groupOwnerAddress == null
                        && none.clientConnectHost() == null
                        && !none.shouldListenForSocket());
        WifiDirect.GroupState stale = WifiDirect.GroupState.of(false, true, "192.168.49.1");
        check("unformed state drops stale owner/address",
                !stale.isGroupOwner && stale.groupOwnerHost == null
                        && stale.equals(none));
        WifiDirect.GroupState owner = WifiDirect.GroupState.of(true, true, "192.168.49.1");
        check("owner state listens and keeps host",
                owner.isGroupOwner && owner.shouldListenForSocket()
                        && "192.168.49.1".equals(owner.groupOwnerHost)
                        && owner.groupOwnerAddress != null
                        && owner.clientConnectHost() == null);
        WifiDirect.GroupState client = WifiDirect.GroupState.of(true, false, "192.168.49.1");
        check("client state dials owner",
                !client.isGroupOwner && !client.shouldListenForSocket()
                        && "192.168.49.1".equals(client.clientConnectHost()));
        WifiDirect.GroupState unsettled = WifiDirect.GroupState.of(true, false, (String) null);
        check("formed but address unsettled: client waits",
                unsettled.groupFormed && unsettled.groupOwnerHost == null
                        && unsettled.clientConnectHost() == null
                        && unsettled.role() == WifiDirect.GroupRole.CLIENT);
        check("group state equality drives transition dedupe",
                owner.equals(WifiDirect.GroupState.of(true, true, "192.168.49.1"))
                        && !owner.equals(client) && !client.equals(none));

        // Peer normalization: dedupe, drop invalid, sort by usefulness.
        List<WifiDirect.Peer> raw = Arrays.asList(
                new WifiDirect.Peer("هاتف بعيد", "11:22:33:44:55:66", UNAVAILABLE),
                new WifiDirect.Peer("المستقبل", "aa:bb:cc:dd:ee:ff", AVAILABLE),
                new WifiDirect.Peer("المستقبل", "AA:BB:CC:DD:EE:FF", UNAVAILABLE),
                new WifiDirect.Peer("بدون عنوان", "", AVAILABLE),
                new WifiDirect.Peer(null, "not-a-mac", AVAILABLE),
                new WifiDirect.Peer("المتصل", "22:33:44:55:66:77", CONNECTED),
                null);
        List<WifiDirect.Peer> peers = WifiDirect.normalizePeers(raw);
        check("peers deduped and invalid dropped", peers.size() == 3);
        check("connected first, available second, unavailable last",
                peers.get(0).isConnected() && peers.get(1).isAvailable()
                        && peers.get(2).status == UNAVAILABLE);
        check("dedupe keeps the more useful status",
                peers.get(1).address.equalsIgnoreCase("aa:bb:cc:dd:ee:ff")
                        && peers.get(1).status == AVAILABLE);
        check("normalize handles null/empty input",
                WifiDirect.normalizePeers(null).isEmpty()
                        && WifiDirect.normalizePeers(Collections.emptyList()).isEmpty());
        check("unnamed peer gets Arabic display name",
                new WifiDirect.Peer("  ", "aa:bb:cc:dd:ee:ff", AVAILABLE)
                        .displayName().equals("جهاز بدون اسم"));

        // Arabic messages: present, distinct where it matters.
        check("error messages present and distinct",
                !WifiDirect.errorMessageAr(0, 34).isEmpty()
                        && !WifiDirect.errorMessageAr(1, 34)
                                .equals(WifiDirect.errorMessageAr(2, 34))
                        && !WifiDirect.errorMessageAr(3, 34).isEmpty()
                        && !WifiDirect.errorMessageAr(99, 34).isEmpty());
        check("pre-33 generic error mentions location toggle",
                WifiDirect.errorMessageAr(0, 32).contains("الموقع")
                        && !WifiDirect.errorMessageAr(0, 34).contains("الموقع"));
        check("device status labels present and distinct",
                !WifiDirect.deviceStatusAr(CONNECTED)
                        .equals(WifiDirect.deviceStatusAr(AVAILABLE))
                        && !WifiDirect.deviceStatusAr(INVITED).isEmpty()
                        && !WifiDirect.deviceStatusAr(FAILED).isEmpty()
                        && !WifiDirect.deviceStatusAr(UNAVAILABLE).isEmpty()
                        && !WifiDirect.deviceStatusAr(99).isEmpty());


        // WPS: push-button only, PIN modes never acceptable.
        // WpsInfo values: PBC=0, DISPLAY=1, KEYPAD=2, LABEL=3, INVALID=4.
        check("secure WPS setup is push-button", WifiDirect.secureWpsSetup() == 0);
        check("PBC acceptable", WifiDirect.isAcceptableWpsSetup(0));
        check("WPS PIN modes rejected",
                !WifiDirect.isAcceptableWpsSetup(2)
                && !WifiDirect.isAcceptableWpsSetup(1)
                && !WifiDirect.isAcceptableWpsSetup(3)
                && !WifiDirect.isAcceptableWpsSetup(4)
                && WifiDirect.isPinWpsSetup(2)
                && WifiDirect.isPinWpsSetup(1)
                && WifiDirect.isPinWpsSetup(3)
                && !WifiDirect.isPinWpsSetup(0));

        // Named WPA2 group (passphrase path replacing WPS).
        check("passphrase length rules",
                WifiDirect.isValidGroupPassphrase("12345678")
                && !WifiDirect.isValidGroupPassphrase("short")
                && !WifiDirect.isValidGroupPassphrase(null)
                && !WifiDirect.isValidGroupPassphrase("has\u00e9accent12"));
        String groupName = WifiDirect.groupNetworkName("sid_ABC-123");
        check("group name built with DIRECT prefix",
                "DIRECT-WALIBRA-sid_ABC-123".equals(groupName)
                && WifiDirect.isValidGroupNetworkName(groupName));
        check("group name sanitizes and caps length",
                WifiDirect.groupNetworkName("a b/c").equals("DIRECT-WALIBRA-abc")
                && WifiDirect.groupNetworkName(
                        "abcdefghijklmnopqrstuvwxyz0123456789").length() == 32
                && WifiDirect.groupNetworkName("!!!") == null
                && WifiDirect.groupNetworkName(null) == null);
        check("group name validation",
                !WifiDirect.isValidGroupNetworkName("WALIBRA-x")
                && !WifiDirect.isValidGroupNetworkName("DIRECT-")
                && !WifiDirect.isValidGroupNetworkName(null));

        // Group cleanup decision on close/failure.
        check("close removes formed group",
                WifiDirect.shouldRemoveGroupOnClose(true, false));
        check("close cancels pending connect/create",
                WifiDirect.shouldRemoveGroupOnClose(false, true));
        check("close with nothing pending is quiet",
                !WifiDirect.shouldRemoveGroupOnClose(false, false));

        System.out.println("WifiDirectTest: " + passed + " checks passed");
    }
}
