package mod.gfix.dev.gravis.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.input.KeyInput;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Login screen shown while the server holds the connection in the
 * configuration phase.
 *
 * When accounts are already saved on this computer they appear as
 * buttons above the form: one click signs in with that token, no
 * password needed. The password fields stay available for a new
 * account or an expired token.
 */
public class GravisLoginScreen extends Screen {

    private static final int MAX_ACCOUNT_BUTTONS = 3;

    private TextFieldWidget usernameField;
    private TextFieldWidget passwordField;
    private ButtonWidget loginButton;

    /*
     * Read once per screen open. render() runs every frame, and the
     * account file is a disk read plus JSON parse, so it must not be
     * touched from there.
     */
    private List<ClientAccounts.Account> accounts = List.of();

    /*
     * Where "Done" and Esc go when this screen was opened from Mod Menu
     * instead of from a live handshake.
     */
    private final Screen parent;

    /*
     * True when the screen belongs to a server that is waiting for the
     * answer. Esc then has to close the connection, otherwise the server
     * keeps the slot reserved until the login timeout.
     */
    private final boolean handshakeScreen;

    /*
     * True when the player came here to add an account: the form starts
     * empty and the headings say so, otherwise it looks like a normal
     * login that just ignored the button.
     */
    private final boolean addingAccount;

    /*
     * Credentials were accepted locally because there is no server to
     * check them yet. The form locks and the button becomes "Done".
     */
    private boolean saved;

    /*
     * The server hung up while the form was waiting for an answer. The
     * widgets were disabled by init() and would stay that way for ever,
     * so they are unlocked once and the reason is drawn instead.
     */
    private boolean lost;

    private String error;

    /**
     * Opened by the handshake. The account list is prefilled, and Esc
     * cancels the connection.
     */
    public GravisLoginScreen() {
        this(null, ClientAuthState.isAddingAccount());
    }

    /**
     * Opened from Mod Menu with no server in sight: the player types the
     * account now, it is stored here, and the next join signs in with it.
     */
    public GravisLoginScreen(Screen parent) {
        this(parent, true);
    }

    private GravisLoginScreen(Screen parent, boolean addingAccount) {
        super(Text.literal("Gravis Login"));

        this.parent = parent;
        this.handshakeScreen = ClientAuthState.isHandshakeActive();
        this.addingAccount = addingAccount;
    }

    @Override
    protected void init() {
        int fieldWidth = 220;
        int centerX = this.width / 2;
        int centerY = this.height / 2;

        this.accounts = new ArrayList<>(ClientAccounts.all());

        this.usernameField = new TextFieldWidget(
                this.textRenderer,
                centerX - fieldWidth / 2,
                centerY - 64,
                fieldWidth,
                20,
                Text.literal("Gravis username")
        );

        this.usernameField.setMaxLength(32);
        this.usernameField.setPlaceholder(
                Text.literal("Gravis username")
        );

        /*
         * In add-account mode the form must start empty: prefilling the
         * account from the last join is what made the button look like it
         * did nothing.
         */
        String prefilled = this.addingAccount
                ? null
                : ClientAuthState.pendingUsername();

        if (!addingAccount && (prefilled == null || prefilled.isBlank())) {
            prefilled = ClientAccounts.activeName();
        }

        if (!addingAccount && (prefilled == null || prefilled.isBlank())) {
            prefilled = this.client != null
                    ? this.client.getSession().getUsername()
                    : "";
        }

        if (prefilled != null && !prefilled.isBlank()) {
            this.usernameField.setText(prefilled);
        }

        this.addDrawableChild(this.usernameField);

        this.passwordField = new TextFieldWidget(
                this.textRenderer,
                centerX - fieldWidth / 2,
                centerY - 38,
                fieldWidth,
                20,
                Text.literal("Password")
        );

        this.passwordField.setMaxLength(1024);
        this.passwordField.setPlaceholder(Text.literal("Password"));

        // Never render the real characters.
        this.passwordField.addFormatter(
                (string, firstCharacterIndex) ->
                        OrderedText.styledForwardsVisitedString(
                                "*".repeat(string.length()),
                                Style.EMPTY
                        )
        );

        this.addDrawableChild(this.passwordField);

        this.loginButton = ButtonWidget.builder(
                        Text.literal(
                                this.handshakeScreen ? "Log in" : "Add account"
                        ),
                        button -> {
                            if (this.saved) {
                                this.close();
                            } else {
                                this.submit();
                            }
                        }
                )
                .dimensions(centerX - 50, centerY - 10, 100, 20)
                .build();

        this.addDrawableChild(this.loginButton);

        if (!this.addingAccount) {
            this.initAccountButtons(centerX, centerY);
        }

        if (ClientAuthState.busyMessage() != null) {
            this.usernameField.setEditable(false);
            this.passwordField.setEditable(false);
            this.loginButton.active = false;
        }

        this.setInitialFocus(this.usernameField);
    }

    private void initAccountButtons(int centerX, int centerY) {
        if (this.accounts.isEmpty()) {
            return;
        }

        String activeName = ClientAccounts.activeName();

        this.accounts.sort(Comparator
                .comparingInt((ClientAccounts.Account account) ->
                        account.username().equalsIgnoreCase(
                                activeName == null ? "" : activeName
                        ) ? 0 : 1)
                .thenComparing(
                        ClientAccounts.Account::username,
                        String.CASE_INSENSITIVE_ORDER
                ));

        int shown = Math.min(MAX_ACCOUNT_BUTTONS, this.accounts.size());
        int buttonWidth = 96;
        int gap = 6;
        int total = shown * buttonWidth + (shown - 1) * gap;
        int x = centerX - total / 2;
        int y = centerY + 32;

        for (int i = 0; i < shown; i++) {
            ClientAccounts.Account account = this.accounts.get(i);

            String label = account.username()
                    + (account.expired() ? " *" : "");

            this.addDrawableChild(
                    ButtonWidget.builder(
                                    Text.literal(label),
                                    button -> this.useAccount(account)
                            )
                            .dimensions(x, y, buttonWidth, 20)
                            .build()
            );

            x += buttonWidth + gap;
        }
    }

    private void useAccount(ClientAccounts.Account account) {
        if (ClientAuthState.busyMessage() != null) {
            return;
        }

        this.usernameField.setText(account.username());

        ClientAccounts.Account fresh = ClientAccounts.find(account.username());

        if (fresh == null || !fresh.hasToken()) {
            this.setError("Saved login expired. Enter your password.");
            this.passwordField.setFocused(true);
            return;
        }

        this.setError(null);

        this.usernameField.setEditable(false);
        this.passwordField.setEditable(false);
        this.loginButton.active = false;

        ClientAuthState.submitToken(fresh.username(), fresh.token());
    }

    private void submit() {
        if (this.saved || ClientAuthState.busyMessage() != null) {
            return;
        }

        String username = this.usernameField.getText().trim();
        String password = this.passwordField.getText();

        if (username.isEmpty()) {
            this.setError("Enter your Gravis username");
            return;
        }

        if (password.isEmpty()) {
            this.setError("Enter your password");
            return;
        }

        this.setError(null);

        /*
         * No server is holding a connection, so there is nobody to check
         * the password right now. Keep it for the next join instead of
         * failing on a screen the player deliberately opened.
         */
        if (!this.handshakeScreen) {
            ClientAuthState.rememberOffline(username, password);
            this.markSaved();
            return;
        }

        this.loginButton.active = false;

        ClientAuthState.submit(username, password);
    }

    /**
     * Locks the form once the account is stored here: nothing can be sent
     * until the player joins a server, so the only useful action left is
     * to close the screen.
     */
    private void markSaved() {
        this.saved = true;

        this.passwordField.setText("");
        this.passwordField.setEditable(false);
        this.usernameField.setEditable(false);

        this.loginButton.setMessage(Text.literal("Done"));
        this.loginButton.active = true;
    }

    public void setError(String error) {
        this.error = error;

        if (this.loginButton != null) {
            this.loginButton.active = true;
            this.usernameField.setEditable(true);
            this.passwordField.setEditable(true);
        }
    }

    @Override
    public boolean keyPressed(KeyInput input) {
        if (input.key() == 257 || input.key() == 335) { // Enter / keypad Enter
            if (this.saved) {
                this.close();
            } else {
                this.submit();
            }

            return true;
        }

        return super.keyPressed(input);
    }

    @Override
    public void render(
            DrawContext context,
            int mouseX,
            int mouseY,
            float delta
    ) {
        this.checkConnectionLost();

        super.render(context, mouseX, mouseY, delta);

        int centerX = this.width / 2;
        int centerY = this.height / 2;

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal(this.addingAccount
                        ? "Add a Gravis account"
                        : "Sign in to the Gravis server"),
                centerX,
                centerY - 104,
                0xFFFFFFFF
        );

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal(this.addingAccount
                        ? "Type the account you want to keep on this computer"
                        : "Use the username and password of your gfix.dev account"),
                centerX,
                centerY - 88,
                0xFFA0A0A0
        );

        if (!this.addingAccount && !this.accounts.isEmpty()) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal("Saved accounts:"),
                    centerX,
                    centerY + 18,
                    0xFFA0A0A0
            );
        }

        if (this.saved) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(
                            "Account added. It signs in on your next join."
                    ),
                    centerX,
                    centerY + 58,
                    0xFF55FF55
            );
        } else if (ClientAuthState.busyMessage() != null) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(ClientAuthState.busyMessage()),
                    centerX,
                    centerY + 58,
                    0xFFA0A0A0
            );
        } else if (ClientAuthState.versionMismatch() != null) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(ClientAuthState.versionMismatch()),
                    centerX,
                    centerY + 58,
                    0xFFFF5555
            );
        } else if (this.lost) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(
                            "Connection to the server was lost. Press Esc to go back."
                    ),
                    centerX,
                    centerY + 58,
                    0xFFFF5555
            );
        } else if (this.error != null) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(this.error),
                    centerX,
                    centerY + 58,
                    0xFFFF5555
            );
        } else if (ClientAuthState.buildOutdated() != null) {
            /*
             * A different build is allowed through: say so, do not block.
             */
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(ClientAuthState.buildOutdated()),
                    centerX,
                    centerY + 58,
                    0xFFFFFF55
            );
        }

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal(this.handshakeScreen
                        ? "Press Esc to cancel"
                        : "Press Esc to go back"),
                centerX,
                centerY + 76,
                0xFF808080
        );

        /*
         * The chat message only helps once the player is in the world, and
         * the login screen is where they actually wait. Bottom-left keeps
         * it clear of the centred form at every GUI scale.
         */
        String update = UpdateCheck.warning();

        if (update != null) {
            context.drawTextWithShadow(
                    this.textRenderer,
                    Text.literal(update),
                    8,
                    this.height - 22,
                    0xFFFFFF55
            );

            context.drawTextWithShadow(
                    this.textRenderer,
                    Text.literal("Download: https://gfix.dev/mods"),
                    8,
                    this.height - 11,
                    0xFFA0A0A0
            );
        }
    }

    /**
     * Unlocks the form once the connection that was supposed to answer is
     * gone. Called every frame, so it has to be cheap and idempotent.
     *
     * A successful login also closes the socket, which is why the screen
     * has to know the difference: {@link ClientAuthState#isFinished()}
     * means the player is on the way into the world, not out of it.
     */
    private void checkConnectionLost() {
        if (this.lost || this.saved || !this.handshakeScreen
                || ClientAuthState.isFinished()
                || ClientAuthState.isHandshakeActive()) {
            return;
        }

        this.lost = true;

        this.usernameField.setEditable(true);
        this.passwordField.setEditable(true);
        this.loginButton.active = true;
    }

    /**
     * From a handshake, Escape abandons the login: the connection is
     * closed (which releases the slot the server holds) and the player
     * returns to the server list. From Mod Menu there is nothing to
     * abandon, so it simply goes back.
     */
    @Override
    public void close() {
        if (this.handshakeScreen) {
            ClientAuthState.cancel();
            return;
        }

        MinecraftClient client = this.client;

        if (client != null) {
            client.setScreen(
                    this.parent == null ? new TitleScreen() : this.parent
            );
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
