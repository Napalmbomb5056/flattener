package flattener;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;

/** Registers the /flatten chat commands and runs the bot once per game tick. */
public final class FlattenerMod implements ClientModInitializer {
    public static final Bot BOT = new Bot();

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(mc -> BOT.tick());
        // Two right-clicks with the selection item (a wooden hoe unless changed) mark the corners and start the dig. FAIL also stops the hoe from tilling.
        UseBlockCallback.EVENT.register((player, level, hand, hit) ->
            level.isClientSide() && hand == InteractionHand.MAIN_HAND && player.getItemInHand(hand).is(Options.item)
                && BOT.hoeClick(hit.getBlockPos()) ? InteractionResult.FAIL : InteractionResult.PASS);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(literal("flatten")
            .executes(c -> run(BOT::help))
            .then(literal("pos1").executes(c -> run(() -> BOT.corner(1))))
            .then(literal("pos2").executes(c -> run(() -> BOT.corner(2))))
            .then(literal("size")
                .then(argument("eastwest", IntegerArgumentType.integer(1, 128))
                    .then(argument("northsouth", IntegerArgumentType.integer(1, 128))
                        .executes(c -> run(() -> BOT.size(
                            IntegerArgumentType.getInteger(c, "eastwest"),
                            IntegerArgumentType.getInteger(c, "northsouth")))))))
            .then(literal("schematic").executes(c -> run(BOT::fromSchematic)))
            .then(literal("floor")
                .executes(c -> run(() -> BOT.floor(null)))
                .then(argument("y", IntegerArgumentType.integer(-64, 320))
                    .executes(c -> run(() -> BOT.floor(IntegerArgumentType.getInteger(c, "y"))))))
            .then(literal("chest").executes(c -> run(BOT::addChest))
                .then(literal("only").executes(c -> run(() -> BOT.onlyPicked(true))))
                .then(literal("any").executes(c -> run(() -> BOT.onlyPicked(false))))
                .then(literal("block").executes(c -> run(BOT::blockChest))))
            .then(literal("gather").executes(c -> run(BOT::markGather))
                .then(literal("clear").executes(c -> run(BOT::clearGather))))
            .then(literal("settings").executes(c -> run(BOT::openSettings)))
            .then(literal("start").executes(c -> run(BOT::start)))
            .then(literal("stop").executes(c -> run(() -> BOT.stop("Stopped."))))
            .then(literal("status").executes(c -> run(BOT::status)))));
    }

    private static int run(Runnable action) {
        action.run();
        return 1;
    }
}
