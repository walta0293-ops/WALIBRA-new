import com.walibra.local.FrameCodec;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

/** Host-side tests for the wire framing. Run: see README-AR.md. */
public class FrameCodecTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAILED: " + name);
        passed++;
        System.out.println("ok - " + name);
    }

    public static void main(String[] args) throws Exception {
        // Arabic diacritized text must survive the round trip byte-exact,
        // as one connected string (never split per letter).
        String arabic = "{\"type\":\"scene\",\"text\":\"السَّلَامُ عَلَيْكُمْ، لَا إِلَهَ إِلَّا ٱللَّه ١٢٣٪ Python 3\"}";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        FrameCodec.writeFrame(out, arabic);
        FrameCodec.writeFrame(out, "{\"type\":\"ping\"}");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bos.toByteArray()));
        check("arabic frame round-trip exact", arabic.equals(FrameCodec.readFrame(in)));
        check("second frame after first", "{\"type\":\"ping\"}".equals(FrameCodec.readFrame(in)));
        check("clean EOF returns null", FrameCodec.readFrame(in) == null);

        // Oversized length header must be rejected, not allocated.
        ByteArrayOutputStream bad = new ByteArrayOutputStream();
        DataOutputStream bout = new DataOutputStream(bad);
        bout.writeInt(FrameCodec.MAX_FRAME_BYTES + 1);
        boolean rejected = false;
        try {
            FrameCodec.readFrame(new DataInputStream(new ByteArrayInputStream(bad.toByteArray())));
        } catch (Exception e) {
            rejected = true;
        }
        check("oversized frame rejected", rejected);

        // Verification number: stable for same inputs, differs with nonce.
        String a = FrameCodec.verificationNumber("123456", "nonce-a");
        String b = FrameCodec.verificationNumber("123456", "nonce-a");
        String c = FrameCodec.verificationNumber("123456", "nonce-b");
        check("verification number is 6 digits", a.matches("\\d{6}"));
        check("verification number deterministic", a.equals(b));
        check("verification number changes with nonce", !a.equals(c));

        
        // Partial header is an error, not clean EOF.
        boolean partialThrew = false;
        try { FrameCodec.readFrame(new DataInputStream(new ByteArrayInputStream(new byte[]{0, 0}))); }
        catch (Exception e) { partialThrew = true; }
        check("partial header rejected", partialThrew);
        // Invalid UTF-8 rejected.
        ByteArrayOutputStream inv = new ByteArrayOutputStream();
        DataOutputStream iout = new DataOutputStream(inv);
        iout.writeInt(2); iout.write(new byte[]{(byte) 0xC3, 0x28});
        boolean utfThrew = false;
        try { FrameCodec.readFrame(new DataInputStream(new ByteArrayInputStream(inv.toByteArray()))); }
        catch (Exception e) { utfThrew = true; }
        check("invalid utf8 rejected", utfThrew);
        // Verification digits stay ASCII under an Arabic locale.
        java.util.Locale prev = java.util.Locale.getDefault();
        java.util.Locale.setDefault(new java.util.Locale("ar", "EG"));
        String vn = FrameCodec.verificationNumber("123456", "nonce-a");
        java.util.Locale.setDefault(prev);
        check("verification ascii digits", vn.matches("[0-9]{6}"));

        // Two-nonce verification binds both phones; nonce helper is strong.
        String v1 = FrameCodec.verificationNumber("12345678", "nonce-a", "nonce-b");
        String v2 = FrameCodec.verificationNumber("12345678", "nonce-a", "nonce-c");
        String v3 = FrameCodec.verificationNumber("12345678", "nonce-b", "nonce-a");
        check("two-nonce verification is 6 digits", v1.matches("[0-9]{6}"));
        check("two-nonce verification changes with responder nonce", !v1.equals(v2));
        check("two-nonce verification is order-sensitive", !v1.equals(v3));
        String n1 = FrameCodec.newNonceHex();
        String n2 = FrameCodec.newNonceHex();
        check("nonce is 128-bit hex", n1.matches("[0-9a-f]{32}"));
        check("nonces are random", !n1.equals(n2));
        // Tight handshake cap rejects an oversized announced frame.
        ByteArrayOutputStream big = new ByteArrayOutputStream();
        DataOutputStream bigOut = new DataOutputStream(big);
        bigOut.writeInt(100000);
        boolean capThrew = false;
        try {
            FrameCodec.readFrame(new DataInputStream(
                    new ByteArrayInputStream(big.toByteArray())), 4096);
        } catch (Exception e) { capThrew = true; }
        check("handshake frame cap enforced", capThrew);
        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}
