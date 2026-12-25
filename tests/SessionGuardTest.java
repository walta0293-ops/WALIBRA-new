import com.walibra.local.SecureChannel;
import com.walibra.local.SessionGuard;

import java.util.Arrays;

/**
 * Host-side tests for SessionGuard: pairing-offer expiry, rotation
 * grace, session-token expiry/revocation, and failed-attempt lockout.
 * All time is injected, so nothing sleeps.
 */
public class SessionGuardTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAILED: " + name);
        passed++;
        System.out.println("ok - " + name);
    }

    public static void main(String[] args) {
        long now = 1_700_000_000_000L;

        // --- offers: random salt/session per offer, expiry enforced ---
        SessionGuard guard = new SessionGuard();
        SessionGuard.PairingOffer offer = guard.newOffer("12345678", now);
        check("offer salt is random 32 bytes",
                offer.salt().length == SecureChannel.RECOMMENDED_SALT_BYTES);
        check("offer has session id and epoch",
                offer.sessionId.length() == 16 && offer.epoch == 1);
        check("offer expiry is QR TTL",
                offer.expiresAtMs == now + SessionGuard.DEFAULT_QR_TTL_MS);
        check("manual code accepted while live",
                guard.acceptsManualCode("12345678", now + 1000));
        check("wrong manual code rejected",
                !guard.acceptsManualCode("87654321", now + 1000));
        check("manual code rejected after expiry",
                !guard.acceptsManualCode("12345678",
                        now + SessionGuard.DEFAULT_QR_TTL_MS));
        check("QR accepted while live",
                guard.acceptsQr(offer.sessionId, "12345678", now + 1000));
        check("QR with wrong session id rejected",
                !guard.acceptsQr("unknown-session", "12345678", now + 1000));
        check("QR rejected after expiry",
                !guard.acceptsQr(offer.sessionId, "12345678",
                        now + SessionGuard.DEFAULT_QR_TTL_MS + 1));
        SessionGuard.PairingOffer offer2 = guard.newOffer("12345678", now);
        check("new offer gets fresh salt and session id",
                !Arrays.equals(offer.salt(), offer2.salt())
                        && !offer.sessionId.equals(offer2.sessionId)
                        && offer2.epoch == 2);
        check("replaced offer QR no longer accepted",
                !guard.acceptsQr(offer.sessionId, "12345678", now + 1000));

        // --- rotation grace: old QR survives briefly, old code does not ---
        SessionGuard g2 = new SessionGuard();
        SessionGuard.PairingOffer before = g2.newOffer("11111111", now);
        SessionGuard.PairingOffer after = g2.rotate("22222222", now + 60_000);
        check("rotation bumps epoch and changes salt/session",
                after.epoch == before.epoch + 1
                        && !Arrays.equals(before.salt(), after.salt())
                        && !before.sessionId.equals(after.sessionId));
        check("old QR accepted inside grace",
                g2.acceptsQr(before.sessionId, "11111111", now + 61_000));
        check("old manual code rejected immediately after rotation",
                !g2.acceptsManualCode("11111111", now + 61_000));
        check("new manual code accepted",
                g2.acceptsManualCode("22222222", now + 61_000));
        check("new QR accepted",
                g2.acceptsQr(after.sessionId, "22222222", now + 61_000));
        long graceEnd = now + 60_000 + SessionGuard.DEFAULT_ROTATION_GRACE_MS;
        check("old QR rejected after grace",
                !g2.acceptsQr(before.sessionId, "11111111", graceEnd + 1));
        check("offerForQr returns the rotated offer in grace",
                g2.offerForQr(before.sessionId, "11111111", now + 61_000) == before);

        // --- QR encode/decode with expiry ---
        String encoded = SessionGuard.encodeOffer(after);
        SessionGuard.PairingOffer decoded =
                SessionGuard.decodeOffer(encoded, now + 61_000, 120_000);
        check("offer encode/decode round-trip", decoded != null
                && decoded.sessionId.equals(after.sessionId)
                && decoded.code().equals("22222222")
                && Arrays.equals(decoded.salt(), after.salt())
                && decoded.expiresAtMs == after.expiresAtMs);
        check("stale QR decode rejected",
                SessionGuard.decodeOffer(encoded,
                        after.expiresAtMs + 120_001, 120_000) == null);
        check("malformed QR decode rejected",
                SessionGuard.decodeOffer("WALIBRA2;junk", now, 0) == null
                        && SessionGuard.decodeOffer(null, now, 0) == null
                        && SessionGuard.decodeOffer("hello", now, 0) == null);

        // --- session tokens: expiry, revocation, reissue ---
        SessionGuard g3 = new SessionGuard();
        String token = g3.issueSessionToken(now);
        check("token is long and validates",
                token.length() >= 40 && g3.validateSessionToken(token, now + 1000));
        check("wrong token rejected",
                !g3.validateSessionToken(token + "x", now + 1000)
                        && !g3.validateSessionToken("", now + 1000)
                        && !g3.validateSessionToken(null, now + 1000));
        check("token rejected after expiry",
                !g3.validateSessionToken(token,
                        now + SessionGuard.DEFAULT_SESSION_TTL_MS));
        check("live session reported", g3.hasLiveSession(now + 1000)
                && !g3.hasLiveSession(now + SessionGuard.DEFAULT_SESSION_TTL_MS));
        String token2 = g3.issueSessionToken(now + 2000);
        check("reissue revokes previous token",
                !g3.validateSessionToken(token, now + 3000)
                        && g3.validateSessionToken(token2, now + 3000));
        g3.revokeSessionToken();
        check("revoked token rejected before expiry",
                !g3.validateSessionToken(token2, now + 3000)
                        && !g3.hasLiveSession(now + 3000));
        String token3 = g3.issueSessionToken(now + 4000);
        check("new token after revocation works",
                g3.validateSessionToken(token3, now + 5000));

        // --- failed-attempt lockout ---
        SessionGuard g4 = new SessionGuard();
        g4.newOffer("12345678", now);
        boolean locked = false;
        for (int i = 0; i < SessionGuard.MAX_FAILED_ATTEMPTS; i++) {
            locked = g4.recordFailedAttempt(now + i);
        }
        check("lockout after max failures", locked && g4.isLockedOut(now + 1000));
        check("even correct code rejected during lockout",
                !g4.acceptsManualCode("12345678", now + 1000));
        check("lockout remaining reported",
                g4.lockoutRemainingMs(now + 1000) > 0);
        long afterLockout = now + SessionGuard.BASE_LOCKOUT_MS + 10_000;
        check("lockout expires", !g4.isLockedOut(afterLockout)
                && g4.acceptsManualCode("12345678", afterLockout));
        g4.recordFailedAttempt(afterLockout);
        g4.recordSuccess();
        check("success resets failures", g4.failedAttempts() == 0
                && !g4.isLockedOut(afterLockout));

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}
