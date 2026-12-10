package me.linstar.illusion;

import com.mojang.logging.LogUtils;
import me.linstar.illusion.data.IllusionData;
import me.linstar.illusion.item.BlockStateTool;
import me.linstar.illusion.item.CopyCrystal;
import me.linstar.illusion.item.IllusionCrystal;
import me.linstar.illusion.item.IllusionItem;
import me.linstar.illusion.item.MovementTool;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Illusion 幻形：让方块实体伪装成别的方块。
 *
 * <p>本版在原有玩法（幻形水晶、复制水晶、方块状态工具、移动工具）之上做了三件事：</p>
 * <ol>
 *   <li>把伪装数据从区块附着数据搬进方块实体持久化 NBT，NBT 格式与旧版一致；</li>
 *   <li>同一份 NBT 里新增独立的 {@code hidden} 布尔标签；</li>
 *   <li>潜行 + Create 扳手右键切换 hidden，隐藏时不渲染伪装、碰撞箱为空。</li>
 * </ol>
 */
@Mod(Illusion.MOD_ID)
public class Illusion {
    public static final String MOD_ID = "illusion";
    public static final Logger LOGGER = LogUtils.getLogger();

    /** Create 扳手的注册名；只按名字判断，不需要依赖 Create 就能编译。 */
    public static final String CREATE_WRENCH = "create:wrench";

    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, MOD_ID);
    public static final DeferredRegister<CreativeModeTab> CREATIVE_MODE_TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID);

    public static final DeferredHolder<Item, IllusionCrystal> ILLUSION_CRYSTAL = ITEMS.register(IllusionCrystal.NAME, IllusionCrystal::new);
    public static final DeferredHolder<Item, BlockStateTool> BLOCK_STATE_TOOL = ITEMS.register(BlockStateTool.NAME, BlockStateTool::new);
    public static final DeferredHolder<Item, MovementTool> MOVEMENT_TOOL = ITEMS.register(MovementTool.NAME, MovementTool::new);
    public static final DeferredHolder<Item, CopyCrystal> COPY_CRYSTAL = ITEMS.register(CopyCrystal.NAME, CopyCrystal::new);

    @SuppressWarnings("unused")
    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TAB = CREATIVE_MODE_TABS.register("example_tab", () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup.illusion_group"))
            .icon(() -> ILLUSION_CRYSTAL.get().getDefaultInstance())
            .displayItems((parameters, output) -> {
                output.accept(ILLUSION_CRYSTAL.get());
                output.accept(COPY_CRYSTAL.get());
                output.accept(BLOCK_STATE_TOOL.get());
                output.accept(MOVEMENT_TOOL.get());
            }).build());

    /** 从 NBT 还原出来的伪装数据，要等下一 tick 方块实体到了客户端再推一次。 */
    private static final Queue<PendingSync> PENDING_SYNCS = new ConcurrentLinkedQueue<>();

    private record PendingSync(ServerLevel level, BlockPos pos) {
    }

    public Illusion(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
        CREATIVE_MODE_TABS.register(modEventBus);
        NeoForge.EVENT_BUS.register(this);
    }

    /**
     * 方块实体的伪装数据改完之后统一走这里：标脏、刷新方块、把数据推给同维度的玩家。
     * 数据本身已经写进方块实体 NBT，所以存档、蓝图、载具打包都会自己带上。
     */
    public static void sync(Level level, BlockPos pos, BlockEntity blockEntity) {
        blockEntity.setChanged();
        BlockState state = level.getBlockState(pos);
        level.sendBlockUpdated(pos, state, state, 3);
        syncToClients(level, blockEntity);
    }

    /**
     * 只把方块实体 NBT 推给客户端（方块实体从 NBT 还原时用）。
     * 推送的标签里一定带 {@code NeoForgeData}，所以伪装被清掉时客户端也会跟着清掉，
     * 不会留下一个看不见数据的"幽灵伪装"。
     */
    public static void syncToClients(Level level, BlockEntity blockEntity) {
        if (!(level instanceof ServerLevel serverLevel) || serverLevel.players().isEmpty()) {
            return;
        }
        ClientboundBlockEntityDataPacket packet = ClientboundBlockEntityDataPacket.create(blockEntity, Illusion::illusionUpdateTag);
        for (ServerPlayer player : serverLevel.players()) {
            player.connection.send(packet);
        }
    }

    private static CompoundTag illusionUpdateTag(BlockEntity blockEntity, HolderLookup.Provider registries) {
        CompoundTag tag = blockEntity.getUpdateTag(registries);
        tag.put(IllusionData.NEOFORGE_DATA, blockEntity.getPersistentData().copy());
        return tag;
    }

    /** 排队到下一 tick 再同步，避免方块实体刚还原、客户端还没有这个方块时白推一次。 */
    public static void queueSync(ServerLevel level, BlockPos pos) {
        for (PendingSync pending : PENDING_SYNCS) {
            if (pending.level == level && pending.pos.equals(pos)) {
                return;
            }
        }
        PENDING_SYNCS.add(new PendingSync(level, pos));
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        PendingSync pending;
        while ((pending = PENDING_SYNCS.poll()) != null) {
            BlockEntity blockEntity = pending.level.getBlockEntity(pending.pos);
            if (blockEntity != null && IllusionData.hasAnyData(blockEntity.getPersistentData())) {
                sync(pending.level, pending.pos, blockEntity);
            }
        }
    }

    private static boolean isCreateWrench(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id != null && CREATE_WRENCH.equals(id.toString());
    }

    /** 用幻形水晶一类的工具时不触发原方块的右键行为（打开箱子之类）。 */
    @SubscribeEvent
    public void onPlayerUse(PlayerInteractEvent.RightClickBlock event) {
        if (event.getSide().isClient()) {
            return;
        }

        ItemStack stack = event.getItemStack();
        if (stack.getItem() instanceof IllusionItem) {
            event.setUseBlock(TriState.FALSE);
            return;
        }

        // 潜行 + Create 扳手右键：切换隐藏
        if (!event.getEntity().isShiftKeyDown() || !isCreateWrench(stack)) {
            return;
        }

        Level level = event.getLevel();
        BlockPos pos = event.getPos();
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity == null || !IllusionData.hasIllusion(blockEntity)) {
            return;
        }

        boolean hidden = !IllusionData.isHidden(blockEntity);
        IllusionData.setHidden(blockEntity, hidden);
        sync(level, pos, blockEntity);

        if (level instanceof ServerLevel serverLevel) {
            serverLevel.sendParticles(ParticleTypes.PORTAL,
                    pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                    24, 0.35D, 0.35D, 0.35D, 0.04D);
        }
        level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS, 1.0F, hidden ? 0.8F : 1.2F);

        if (event.getEntity() instanceof ServerPlayer serverPlayer) {
            serverPlayer.displayClientMessage(Component.translatable(hidden ? "text.illusion.hidden.on" : "text.illusion.hidden.off"), true);
        }

        event.setUseBlock(TriState.FALSE);
        event.setUseItem(TriState.FALSE);
        event.setCancellationResult(InteractionResult.SUCCESS);
        event.setCanceled(true);
    }
}
