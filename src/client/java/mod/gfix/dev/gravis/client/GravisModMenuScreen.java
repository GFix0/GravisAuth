package mod.gfix.dev.gravis.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Mod Menu screen: the Gravis account manager.
 *
 * Every saved account is a row. Clicking a row makes it the active
 * account and, when already connected, reconnects so the handshake uses
 * it. "Add account" opens the login form right away: connected, it
 * reconnects and asks for the new credentials; not connected, the
 * credentials are kept for the next join and the entry shows as pending.
 *
 * Only tokens are stored; switching never asks for a password unless the
 * token was rejected or the player explicitly adds a new account.
 */
public final class GravisModMenuScreen extends Screen {

    private static final int MAX_ROWS = 4;
    private static final int ROW_WIDTH = 160;
    private static final int REMOVE_WIDTH = 52;
    private static final int ROW_HEIGHT = 20;
    private static final int ROW_SPACING = 24;
    private static final int BUTTON_WIDTH = 220;

    private final Screen parent;

    private List<ClientAccounts.Account> accounts;
    private String activeName;
    private ServerInfo serverInfo;
    private boolean connected;
    private String notice;

    public GravisModMenuScreen(Screen parent) {
        super(Text.literal("Gravis"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        MinecraftClient client = this.client;

        this.accounts = new ArrayList<>(ClientAccounts.all());
        this.activeName = ClientAccounts.activeName();
        this.connected = client != null && client.getNetworkHandler() != null;
        this.serverInfo = client == null
                ? null
                : client.getCurrentServerEntry();

        this.accounts.sort(Comparator
                .comparingInt((ClientAccounts.Account account) ->
                        account.username().equalsIgnoreCase(
                                this.activeName == null ? "" : this.activeName
                        ) ? 0 : 1)
                .thenComparing(
                        ClientAccounts.Account::username,
                        String.CASE_INSENSITIVE_ORDER
                ));

        int centerX = this.width / 2;
        int y = this.top() + 40;
        int rowX = centerX - (ROW_WIDTH + 4 + REMOVE_WIDTH) / 2;

        int shown = Math.min(MAX_ROWS, this.accounts.size());

        for (int i = 0; i < shown; i++) {
            ClientAccounts.Account account = this.accounts.get(i);

            this.addDrawableChild(
                    ButtonWidget.builder(
                                    Text.literal(this.label(account)),
                                    button -> this.switchTo(account.username())
                            )
                            .dimensions(rowX, y, ROW_WIDTH, ROW_HEIGHT)
                            .tooltip(Tooltip.of(Text.literal(
                                    "Sign in with this account"
                            )))
                            .build()
            );

            this.addDrawableChild(
                    ButtonWidget.builder(
                                    Text.literal("Remove"),
                                    button -> this.remove(account.username())
                            )
                            .dimensions(
                                    rowX + ROW_WIDTH + 4,
                                    y,
                                    REMOVE_WIDTH,
                                    ROW_HEIGHT
                            )
                            .build()
            );

            y += ROW_SPACING;
        }

        y += 8;

        this.addDrawableChild(
                ButtonWidget.builder(
                                Text.literal("Add account"),
                                button -> this.addAccount()
                        )
                        .dimensions(
                                centerX - BUTTON_WIDTH / 2,
                                y,
                                BUTTON_WIDTH,
                                ROW_HEIGHT
                        )
                        .tooltip(Tooltip.of(Text.literal(
                                "Sign in with a different account"
                        )))
                        .build()
        );

        y += ROW_SPACING;

        if (this.connected) {
            this.addDrawableChild(
                    ButtonWidget.builder(
                                    Text.literal("Disconnect"),
                                    button -> this.disconnect()
                            )
                            .dimensions(
                                    centerX - BUTTON_WIDTH / 2,
                                    y,
                                    BUTTON_WIDTH,
                                    ROW_HEIGHT
                            )
                            .build()
            );

            y += ROW_SPACING;
        }

        this.addDrawableChild(
                ButtonWidget.builder(
                                Text.literal("Done"),
                                button -> this.close()
                        )
                        .dimensions(
                                centerX - BUTTON_WIDTH / 2,
                                y,
                                BUTTON_WIDTH,
                                ROW_HEIGHT
                        )
                        .build()
        );
    }

    private int top() {
        return Math.max(20, this.height / 2 - 96);
    }

    private String label(ClientAccounts.Account account) {
        String name = account.username();

        if (account.pending()) {
            return name + "  (pending)";
        }

        if (this.activeName != null
                && this.activeName.equalsIgnoreCase(name)) {
            return name + "  (active)";
        }

        if (account.expired()) {
            return name + "  (expired)";
        }

        return name;
    }

    private boolean canReconnect() {
        return this.serverInfo != null
                && !this.serverInfo.isLocal()
                && !this.serverInfo.isRealm()
                && this.serverInfo.address != null
                && ServerAddress.isValid(this.serverInfo.address);
    }

    private void switchTo(String username) {
        ClientAccounts.setActive(username);
        this.activeName = username;

        if (this.connected && this.canReconnect()) {
            this.reconnect("Switching to " + username + "\u2026");
            return;
        }

        ClientAccounts.Account account = ClientAccounts.find(username);

        this.notice = account != null && !account.hasToken()
                ? "Join a server to finish adding " + username + "."
                : "The next join will sign in as " + username + ".";

        this.clearAndInit();
    }

    private void addAccount() {
        MinecraftClient client = this.client;

        if (client == null) {
            return;
        }

        if (this.connected && this.canReconnect()) {
            ClientAuthState.forcePasswordNextLogin();
            this.reconnect("Sign in with another account\u2026");
            return;
        }

        /*
         * Nothing to reconnect to, but the account can still be typed in
         * now: the screen stores it and the next join signs in with it.
         */
        client.setScreen(new GravisLoginScreen(this));
    }

    private void remove(String username) {
        ClientAccounts.remove(username);
        this.notice = "Removed " + username + ".";
        this.clearAndInit();
    }

    private void disconnect() {
        MinecraftClient client = this.client;

        if (client != null && client.getNetworkHandler() != null) {
            client.disconnect(Text.literal(
                    "Disconnected from the server."
            ));
            return;
        }

        this.clearAndInit();
    }

    private void reconnect(String reason) {
        MinecraftClient client = this.client;
        ServerInfo info = this.serverInfo;

        if (client == null || info == null) {
            this.close();
            return;
        }

        client.disconnect(Text.literal(reason));

        ConnectScreen.connect(
                new MultiplayerScreen(new TitleScreen()),
                client,
                ServerAddress.parse(info.address),
                info,
                false,
                null
        );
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
        int top = this.top();

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal("Gravis"),
                centerX,
                top,
                0xFFFFFFFF
        );

        String active = this.activeName == null
                ? "none"
                : this.activeName;

        if (this.accounts.size() > MAX_ROWS) {
            active += "   (+" + (this.accounts.size() - MAX_ROWS) + " more)";
        }

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal("Active account: " + active),
                centerX,
                top + 14,
                0xFF55FF55
        );

        if (this.accounts.isEmpty()) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal("No saved accounts on this computer"),
                    centerX,
                    top + 60,
                    0xFFA0A0A0
            );
        }

        if (this.notice != null) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(this.notice),
                    centerX,
                    this.height - 44,
                    0xFFFFFF55
            );
        }

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal(this.connected
                        ? "Click an account to sign in with it."
                        : "Add account stores it here; the next join "
                                + "signs in with it."),
                centerX,
                this.height - 28,
                0xFF808080
        );
    }

    @Override
    public boolean shouldPause() {
        return true;
    }

    @Override
    public void close() {
        if (this.client != null) {
            this.client.setScreen(
                    this.parent == null ? new TitleScreen() : this.parent
            );
        }
    }
}
