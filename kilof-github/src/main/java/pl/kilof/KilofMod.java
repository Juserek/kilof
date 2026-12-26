package pl.kilof;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class KilofMod implements ModInitializer {
    private static final String TAG = "kilof_typ";
    private static final int LIMIT_ZYLY = 64;

    /** promien = ile kratek od srodka, glebokosc = ile warstw w przod */
    private enum Typ {
        K3("3x3", "Kilof 3x3", 1, 1),
        K5("5x5", "Kilof 5x5", 2, 1),
        K7("7x7", "Kilof 7x7", 3, 1),
        K9("9x9", "Kilof 9x9", 4, 1),
        TUNEL("tunel", "Kilof tunelowy 3x3x5", 1, 5),
        ZYLA("zyla", "Kilof zylowy", 0, 0);

        final String id;
        final String nazwa;
        final int promien;
        final int glebokosc;

        Typ(String id, String nazwa, int promien, int glebokosc) {
            this.id = id;
            this.nazwa = nazwa;
            this.promien = promien;
            this.glebokosc = glebokosc;
        }
    }

    private final Map<UUID, Direction> strony = new HashMap<>();
    private boolean kopie = false; // blokuje reakcje lancuchowa

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> {
            LiteralArgumentBuilder<CommandSourceStack> komenda = Commands.literal("kilof")
                    .executes(ctx -> daj(ctx.getSource(), Typ.values()));
            for (Typ typ : Typ.values()) {
                komenda.then(Commands.literal(typ.id)
                        .executes(ctx -> daj(ctx.getSource(), typ)));
            }
            dispatcher.register(komenda);
        });

        // Przed zniszczeniem bloku zapamietujemy, w ktora sciane patrzy gracz
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
            if (!kopie && odczytajTyp(player.getMainHandItem()) != null) {
                strony.put(player.getUUID(), sciana(player));
            }
            return true;
        });

        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (kopie || !(player instanceof ServerPlayer gracz)) return;
            Typ typ = odczytajTyp(gracz.getMainHandItem());
            Direction strona = strony.remove(gracz.getUUID());
            // Kucanie = zwykle kopanie jednego bloku
            if (typ == null || strona == null || gracz.isShiftKeyDown()) return;
            if (!state.is(BlockTags.MINEABLE_WITH_PICKAXE)) return;

            kopie = true;
            try {
                if (typ == Typ.ZYLA) {
                    kopZyle(level, gracz, pos, state);
                } else {
                    kopObszar(level, gracz, pos, strona, typ);
                }
            } finally {
                kopie = false;
            }
        });
    }

    private static int daj(CommandSourceStack source, Typ... typy) throws CommandSyntaxException {
        ServerPlayer gracz = source.getPlayerOrException();
        for (Typ typ : typy) {
            ItemStack kilof = new ItemStack(Items.NETHERITE_PICKAXE);
            CompoundTag dane = new CompoundTag();
            dane.putString(TAG, typ.id);
            kilof.set(DataComponents.CUSTOM_DATA, CustomData.of(dane));
            kilof.set(DataComponents.CUSTOM_NAME, Component.literal(typ.nazwa));
            kilof.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
            if (!gracz.getInventory().add(kilof)) {
                gracz.drop(kilof, false);
            }
        }
        source.sendSuccess(() -> Component.literal("Dostales kilof(y): " + typy.length), false);
        return typy.length;
    }

    private static Typ odczytajTyp(ItemStack stack) {
        CustomData dane = stack.get(DataComponents.CUSTOM_DATA);
        if (dane == null) return null;
        String id = dane.copyTag().getStringOr(TAG, "");
        for (Typ typ : Typ.values()) {
            if (typ.id.equals(id)) return typ;
        }
        return null;
    }

    private static Direction sciana(Player player) {
        HitResult trafienie = player.pick(player.blockInteractionRange() + 1.0, 1.0F, false);
        if (trafienie instanceof BlockHitResult blok && trafienie.getType() == HitResult.Type.BLOCK) {
            return blok.getDirection();
        }
        return Direction.orderedByNearest(player)[0].getOpposite();
    }

    private static void kopObszar(Level level, ServerPlayer gracz, BlockPos srodek, Direction strona, Typ typ) {
        Direction wPrzod = strona.getOpposite();
        int r = typ.promien;
        for (int glebia = 0; glebia < typ.glebokosc; glebia++) {
            BlockPos warstwa = srodek.relative(wPrzod, glebia);
            for (int a = -r; a <= r; a++) {
                for (int b = -r; b <= r; b++) {
                    BlockPos cel = switch (strona.getAxis()) {
                        case X -> warstwa.offset(0, a, b);
                        case Y -> warstwa.offset(a, 0, b);
                        case Z -> warstwa.offset(a, b, 0);
                    };
                    if (cel.equals(srodek)) continue;
                    BlockState stan = level.getBlockState(cel);
                    if (mozna(level, cel, stan)) {
                        gracz.gameMode.destroyBlock(cel);
                    }
                }
            }
        }
    }

    private static void kopZyle(Level level, ServerPlayer gracz, BlockPos start, BlockState wzor) {
        ArrayDeque<BlockPos> kolejka = new ArrayDeque<>();
        Set<BlockPos> sprawdzone = new HashSet<>();
        kolejka.add(start);
        sprawdzone.add(start);
        int wykopane = 0;

        while (!kolejka.isEmpty() && wykopane < LIMIT_ZYLY) {
            BlockPos teraz = kolejka.poll();
            for (int x = -1; x <= 1; x++) {
                for (int y = -1; y <= 1; y++) {
                    for (int z = -1; z <= 1; z++) {
                        BlockPos cel = teraz.offset(x, y, z);
                        if (wykopane >= LIMIT_ZYLY || !sprawdzone.add(cel)) continue;
                        BlockState stan = level.getBlockState(cel);
                        if (stan.getBlock() == wzor.getBlock() && mozna(level, cel, stan)) {
                            if (gracz.gameMode.destroyBlock(cel)) {
                                wykopane++;
                                kolejka.add(cel);
                            }
                        }
                    }
                }
            }
        }
    }

    private static boolean mozna(Level level, BlockPos pos, BlockState stan) {
        return !stan.isAir()
                && stan.is(BlockTags.MINEABLE_WITH_PICKAXE)
                && stan.getDestroySpeed(level, pos) >= 0; // bez bedrocka
    }
}
