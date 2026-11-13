package mod.gfix.dev.gravis.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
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
     * True when the player came here from "Add account": the form starts
     * empty and the headings say so, otherwise it looks like a normal
     * login that just ignored the button.
     */
    private boolean addingAccount;

    private String error;

    public GravisLoginScreen() {
        super(Text.literal("Gravis Login"));
    }

    @Override
    protected void init() {
        int fieldWidth = 220;
        int centerX = this.width / 2;
        int centerY = this.height / 2;

        this.accounts = new ArrayList<>(ClientAccounts.all());
        this.addingAccount = ClientAuthState.isAddingAccount();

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

        String prefilled = ClientAuthState.pendingUsername();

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
                        Text.literal("Log in"),
                        button -> this.submit()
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
        if (ClientAuthState.busyMessage() != null) {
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
        this.loginButton.active = false;

        ClientAuthState.submit(username, password);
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
            this.submit();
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
                0xFFFFFF
        );

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal(this.addingAccount
                        ? "Type the account you want to keep on this computer"
                        : "Use the username and password of your gfix.dev account"),
                centerX,
                centerY - 88,
                0xA0A0A0
        );

        if (!this.addingAccount && !this.accounts.isEmpty()) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal("Saved accounts:"),
                    centerX,
                    centerY + 18,
                    0xA0A0A0
            );
        }

        if (ClientAuthState.busyMessage() != null) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(ClientAuthState.busyMessage()),
                    centerX,
                    centerY + 58,
                    0xA0A0A0
            );
        } else if (this.error != null) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(this.error),
                    centerX,
                    centerY + 58,
                    0xFF5555
            );
        }

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal("Press Esc to cancel"),
                centerX,
                centerY + 76,
                0x808080
        );
    }

    /**
     * Escape abandons the login: the connection is closed (which releases
     * the slot the server holds) and the player returns to the server list.
     */
    @Override
    public void close() {
        ClientAuthState.cancel();
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
