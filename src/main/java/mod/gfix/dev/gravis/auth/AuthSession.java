package mod.gfix.dev.gravis.auth;

import java.security.KeyPair;
import java.util.concurrent.ScheduledFuture;

/**
 * Authentication state for one connection that is still in the
 * configuration phase.
 */
public final class AuthSession {

    private final KeyPair keyPair;
    private final long createdAt;
    private final int maxAttempts;

    private int attempts;
    private boolean authenticated;
    private boolean closed;

    /**
     * Set once the client proved it has the mod by registering the
     * {@code gravis:auth} channel.
     */
    private boolean clientModDetected;

    /**
     * The repeating "does this client have the mod" probe. Cancelled as
     * soon as it has an answer, so it does not keep firing for the rest
     * of the connection's life.
     */
    private ScheduledFuture<?> modCheck;

    /**
     * The keep-alive ping. Also cancelled once the session is over;
     * otherwise every connection leaves a task behind that keeps waking
     * up every few seconds for the lifetime of the server.
     */
    private ScheduledFuture<?> keepAlive;

    public AuthSession(KeyPair keyPair, int maxAttempts) {
        this.keyPair = keyPair;
        this.maxAttempts = maxAttempts;
        this.createdAt = System.currentTimeMillis();
    }

    public KeyPair getKeyPair() {
        return keyPair;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public int getAttempts() {
        return attempts;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    /**
     * @return true when another attempt is still allowed
     */
    public boolean registerFailure() {
        attempts++;
        return attempts < maxAttempts;
    }

    public boolean isAuthenticated() {
        return authenticated;
    }

    public void setAuthenticated(boolean authenticated) {
        this.authenticated = authenticated;

        if (authenticated) {
            cancelTasks();
        }
    }

    public boolean hasClientMod() {
        return clientModDetected;
    }

    public void setClientModDetected(boolean detected) {
        this.clientModDetected = detected;

        if (detected) {
            cancelModCheck();
        }
    }

    public void setModCheck(ScheduledFuture<?> task) {
        this.modCheck = task;

        // The probe may already have finished while the task was being
        // scheduled (a fast client). Do not keep it around in that case.
        if (clientModDetected || authenticated || closed) {
            cancelModCheck();
        }
    }

    public void cancelModCheck() {
        ScheduledFuture<?> task = modCheck;
        modCheck = null;

        if (task != null) {
            task.cancel(false);
        }
    }

    public void setKeepAlive(ScheduledFuture<?> task) {
        this.keepAlive = task;

        if (authenticated || closed) {
            cancelKeepAlive();
        }
    }

    public void cancelKeepAlive() {
        ScheduledFuture<?> task = keepAlive;
        keepAlive = null;

        if (task != null) {
            task.cancel(false);
        }
    }

    public boolean isClosed() {
        return closed;
    }

    public void close() {
        this.closed = true;
        cancelTasks();
    }

    private void cancelTasks() {
        cancelModCheck();
        cancelKeepAlive();
    }
}
