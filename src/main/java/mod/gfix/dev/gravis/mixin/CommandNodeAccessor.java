package mod.gfix.dev.gravis.mixin;

import com.mojang.brigadier.tree.CommandNode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/**
 * Brigadier keeps every child in three maps. Command parsing reads
 * {@code literals}, while tree sync and suggestions read {@code children},
 * so dropping a vanilla command means removing it from both.
 *
 * <p>The fields are {@code private final} and the map is the only mutable
 * part, which is why an accessor is enough: we remove an entry, we never
 * replace the map.
 */
@Mixin(CommandNode.class)
public interface CommandNodeAccessor {

    @Accessor("children")
    Map gravis$getChildren();

    @Accessor("literals")
    Map gravis$getLiterals();
}
