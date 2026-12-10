package me.linstar.illusion.data;

import com.google.common.collect.ImmutableList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 幻形数据：伪装成的方块、方块状态序号、渲染偏移，以及方块实体 NBT 里的 hidden 开关。
 *
 * <p>所有数据都存在方块实体的持久化 NBT（{@link BlockEntity#getPersistentData()}）里：</p>
 * <pre>
 *   IllusionData: { oX, oY, oZ, type, data: { id, state } }   // 伪装
 *   hidden:       1b                                          // 隐藏开关，独立读写
 * </pre>
 *
 * <p>NeoForge 会把这份持久化数据写进方块实体 NBT 的 {@code NeoForgeData} 标签，
 * 所以 Create 蓝图（结构模板）和 Contraption 打包方块实体时能一起带走，解包时原样还原。</p>
 */
public final class IllusionData {
    /** 伪装数据在主标签里的键名（与旧版 Illusion 保持一致）。 */
    public static final String NAME = "IllusionData";
    /** 隐藏开关在方块实体持久化 NBT 根上的键名。 */
    public static final String HIDDEN = "hidden";
    /** NeoForge 把持久化数据存进方块实体 NBT 时用的键名。 */
    public static final String NEOFORGE_DATA = "NeoForgeData";

    private static final String OFFSET_X = "oX";
    private static final String OFFSET_Y = "oY";
    private static final String OFFSET_Z = "oZ";
    private static final String TYPE = "type";
    private static final String DATA = "data";
    private static final String ID = "id";
    private static final String STATE = "state";
    private static final String AIR = "minecraft:air";
    /** 数据类型：0 = 普通方块（旧版剩下的两个类型依赖 Yuushya，本版不再使用）。 */
    private static final int TYPE_BLOCK = 0;

    private Vec3 offset;
    private final Block block;
    private int state;

    private IllusionData(Vec3 offset, Block block, int state) {
        this.offset = offset;
        this.block = block;
        this.state = clamp(block, state);
    }

    /**
     * 从 NBT 读出一份伪装数据。数据结构与旧版一致，旧存档里的数据可以直接读出来。
     */
    public IllusionData(CompoundTag tag) {
        this(
                new Vec3(tag.getDouble(OFFSET_X), tag.getDouble(OFFSET_Y), tag.getDouble(OFFSET_Z)),
                resolve(tag.getCompound(DATA).getString(ID)),
                tag.getCompound(DATA).getInt(STATE)
        );
    }

    public static IllusionData of(Block block, int state) {
        return new IllusionData(Vec3.ZERO, block, state);
    }

    public static IllusionData of(Block block) {
        return new IllusionData(Vec3.ZERO, block, 0);
    }

    /** 写成 NBT（保持旧版 Illusion 的格式）。 */
    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putDouble(OFFSET_X, this.offset.x);
        tag.putDouble(OFFSET_Y, this.offset.y);
        tag.putDouble(OFFSET_Z, this.offset.z);
        tag.putInt(TYPE, TYPE_BLOCK);

        CompoundTag data = new CompoundTag();
        data.putString(ID, blockId(this.block));
        data.putInt(STATE, this.state);
        tag.put(DATA, data);

        return tag;
    }

    public Block getBlock() {
        return this.block;
    }

    public int getState() {
        return this.state;
    }

    public void setState(int state) {
        this.state = clamp(this.block, state);
    }

    public Vec3 getOffset() {
        return this.offset;
    }

    public void setOffset(Vec3 offset) {
        this.offset = offset;
    }

    /** 伪装成的方块状态，渲染和方块状态工具都用它。 */
    public BlockState getBlockState() {
        ImmutableList<BlockState> states = this.block.getStateDefinition().getPossibleStates();
        if (states.isEmpty()) {
            return Blocks.AIR.defaultBlockState();
        }
        return states.get(Math.floorMod(this.state, states.size()));
    }

    /* ------------------------------------------------------------------ */
    /* 方块实体 NBT 读写                                                    */
    /* ------------------------------------------------------------------ */

    /** 把伪装数据写进方块实体 NBT；传 null 表示连隐藏开关一起清掉。 */
    public static void saveToBlockEntity(BlockEntity blockEntity, @Nullable IllusionData data) {
        CompoundTag tag = blockEntity.getPersistentData();
        if (data == null) {
            tag.remove(NAME);
            tag.remove(HIDDEN);
        } else {
            tag.put(NAME, data.save());
        }
    }

    @Nullable
    public static IllusionData get(BlockEntity blockEntity) {
        try {
            CompoundTag tag = blockEntity.getPersistentData();
            if (!tag.contains(NAME, Tag.TAG_COMPOUND)) {
                return null;
            }
            return new IllusionData(tag.getCompound(NAME));
        } catch (Exception ignored) {
            return null;
        }
    }

    @Nullable
    public static IllusionData get(BlockGetter getter, BlockPos pos) {
        if (getter == null) {
            return null;
        }
        try {
            BlockEntity blockEntity = getter.getBlockEntity(pos);
            return blockEntity == null ? null : get(blockEntity);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 这个方块是否有伪装（渲染 mixin 用）。 */
    public static boolean containsData(BlockGetter getter, BlockPos pos) {
        return get(getter, pos) != null;
    }

    public static boolean hasIllusion(BlockEntity blockEntity) {
        try {
            return blockEntity.getPersistentData().contains(NAME, Tag.TAG_COMPOUND);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean isHidden(BlockEntity blockEntity) {
        try {
            return blockEntity.getPersistentData().getBoolean(HIDDEN);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean isHidden(BlockGetter getter, BlockPos pos) {
        if (getter == null) {
            return false;
        }
        try {
            BlockEntity blockEntity = getter.getBlockEntity(pos);
            return blockEntity != null && isHidden(blockEntity);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void setHidden(BlockEntity blockEntity, boolean hidden) {
        CompoundTag tag = blockEntity.getPersistentData();
        if (hidden) {
            tag.putBoolean(HIDDEN, true);
        } else {
            tag.remove(HIDDEN);
        }
    }

    /**
     * 一个原始 NBT（可能是方块实体完整 NBT，也可能是持久化数据本身）里是否带伪装或隐藏标记。
     * 收发方块实体的更新包时用来判断要不要刷新方块。
     */
    public static boolean hasAnyData(@Nullable CompoundTag tag) {
        if (tag == null) {
            return false;
        }
        if (tag.contains(NAME) || tag.getBoolean(HIDDEN)) {
            return true;
        }
        if (tag.contains(NEOFORGE_DATA, Tag.TAG_COMPOUND)) {
            CompoundTag nested = tag.getCompound(NEOFORGE_DATA);
            return nested.contains(NAME) || nested.getBoolean(HIDDEN);
        }
        return false;
    }

    private static int clamp(Block block, int state) {
        int size = block.getStateDefinition().getPossibleStates().size();
        return size <= 0 ? 0 : Math.floorMod(state, size);
    }

    private static Block resolve(String id) {
        ResourceLocation location = ResourceLocation.tryParse(id);
        if (location == null) {
            return Blocks.AIR;
        }
        Block block = BuiltInRegistries.BLOCK.get(location);
        return block == null ? Blocks.AIR : block;
    }

    private static String blockId(Block block) {
        ResourceLocation location = BuiltInRegistries.BLOCK.getKey(block);
        return location == null ? AIR : location.toString();
    }
}
