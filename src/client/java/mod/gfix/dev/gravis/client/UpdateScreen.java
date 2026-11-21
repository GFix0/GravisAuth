package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.Gravis;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

/**
 * Shown once per launch, over the title screen, when a newer build is
 * published.
 *
 * <p>A line in the corner was too easy to miss and a toast disappears
 * after a few seconds; a player who never noticed either went on to join
 * with an old build. This screen stops the launch before that and offers
 * the one action that fixes it.
 *
 * <p>"Update now" downloads the build and arms the swap. The game then
 * closes by itself, because the jar cannot be replaced while it is
 * running; the helper finishes the install a moment later, and the next
 * start is on the new build.
 */
public final class UpdateScreen extends Screen {

    /** Set when the player chooses "Later", so it does not return this launch. */
    private static boolean dismissed;

    private final Screen parent;

    private ButtonWidget update;
    private ButtonWidget later;

    /** Ticks left before the game closes, or -1 while nothing is armed. */
    private int closing = -1;

    public UpdateScreen(Screen parent) {
        super(Text.literal("Gravis update"));
        this.parent = parent;
    }

    public static boolean wasDismissed() {
        return dismissed;
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;
        int centerY = this.height / 2;

        this.update = ButtonWidget.builder(
                        Text.literal("Update now"),
                        button -> this.install()
                )
                .dimensions(centerX - 105, centerY + 26, 100, 20)
                .build();

        this.later = ButtonWidget.builder(
                        Text.literal("Later"),
                        button -> this.close()
                )
                .dimensions(centerX + 5, centerY + 26, 100, 20)
                .build();

        this.addDrawableChild(this.update);
        this.addDrawableChild(this.later);

        this.refresh();
    }

    /** Keeps the buttons in step with the installer. */
    public void refresh() {
        if (this.update == null || this.later == null) {
            return;
        }

        UpdateInstaller.State state = UpdateInstaller.state();

        boolean busy = state == UpdateInstaller.State.RUNNING;

        this.update.active = !busy && state != UpdateInstaller.State.READY;
        this.later.active = !busy;

        this.update.setMessage(Text.literal(switch (state) {
            case RUNNING -> "Working\u2026";
            case READY -> "Updated";
            case FAILED -> "Try again";
            default -> "Update now";
        }));
    }

    private void install() {
        String latest = UpdateCheck.latest();

        if (latest == null) {
            this.close();
            return;
        }

        UpdateInstaller.start(latest);

        this.update.active = false;
        this.later.active = false;
        this.update.setMessage(Text.literal("Working\u2026"));
    }

    @Override
    public void tick() {
        /*
         * The installer finishes on its own thread; re-reading its state
         * here is what turns the buttons around when it is done, without
         * the installer having to know which screen is open.
         */
        this.refresh();

        if (this.closing < 0
                && UpdateInstaller.state() == UpdateInstaller.State.READY) {
            this.closing = 100;
        }

        if (this.closing > 0) {
            this.closing--;

            if (this.closing == 0 && this.client != null) {
                this.client.scheduleStop();
            }
        }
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
                Text.literal("Gravis " + UpdateCheck.latest() + " is available"),
                centerX,
                centerY - 60,
                0xFFFFFFFF
        );

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal("You have " + Gravis.VERSION + "."),
                centerX,
                centerY - 44,
                0xFFA0A0A0
        );

        UpdateInstaller.State state = UpdateInstaller.state();

        String line = null;
        int color = 0xFFA0A0A0;

        switch (state) {
            case RUNNING -> line = UpdateInstaller.status();
            case FAILED -> {
                line = UpdateInstaller.error();
                color = 0xFFFF5555;
            }
            case READY -> {
                line = "Update ready.";
                color = 0xFF55FF55;
            }
            default -> {
            }
        }

        if (line != null) {
            context.drawCenteredTextWithShadow(
                    this.textRenderer,
                    Text.literal(line),
                    centerX,
                    centerY + 54,
                    color
            );
        }

        String hint = switch (state) {
            case READY -> "Minecraft closes now. Start it again: it will run "
                    + UpdateInstaller.installed() + ".";
            case FAILED -> "Or download it yourself: gfix.dev/mods";
            default -> "Minecraft closes so the jar can be replaced.";
        };

        context.drawCenteredTextWithShadow(
                this.textRenderer,
                Text.literal(hint),
                centerX,
                centerY + 74,
                0xFF808080
        );
    }

    @Override
    public boolean shouldPause() {
        return true;
    }

    @Override
    public void close() {
        dismissed = true;

        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }
}
