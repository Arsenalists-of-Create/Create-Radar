package com.happysg.radar.block.backup;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.networking.packets.BackupDrivePacket;
import com.happysg.radar.networking.packets.BackupDrivePacket.Action;
import com.happysg.radar.registry.ModGuiTextures;
import com.simibubi.create.foundation.gui.AllIcons;
import com.simibubi.create.foundation.gui.widget.IconButton;
import net.createmod.catnip.gui.AbstractSimiScreen;
import net.createmod.catnip.gui.element.GuiGameElement;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.util.List;

public class BackupDriveScreen extends AbstractSimiScreen {
    private static final ModGuiTextures BACKGROUND = ModGuiTextures.BACKUP_DRIVE;
    private static final String KEY = CreateRadar.MODID + ".backup_drive.";
    private static final String[] AXES = {"X", "Y", "Z"};

    // Positions in the texture
    private static final int WELL_X = 50;
    private static final int WELL_PITCH = 48;
    private static final int WELL_WIDTH = 44;
    private static final int WELL_HEIGHT = 18;
    private static final int[] ROW_Y = {20, 42};
    private static final int STATUS_Y = 64;
    private static final int BUTTON_Y = 93;

    private static final int LABEL_COLOR = 0xD8D2C4;
    private static final int AXIS_COLOR = 0x9A958A;
    private static final int LOCKED_COLOR = 0x8C8C8C;
    private static final int VALUE_COLOR = 0xFFFFFF;
    private static final int INVALID_COLOR = 0xFF6A5E;
    private static final int STORED_COLOR = 0x8FE388;
    private static final int WARNING_COLOR = 0xFFC861;

    private static final int SAVE_ANSWER_TICKS = 15;
    private static final int MESSAGE_TICKS = 80;

    private BackupDriveBlockEntity drive;
    /** Size X/Y/Z, then offset X/Y/Z. */
    private final int[] values = new int[6];
    private final EditBox[] fields = new EditBox[6];

    private IconButton centerButton;
    private IconButton previewButton;
    private IconButton saveButton;
    private IconButton loadButton;
    private IconButton clearButton;

    private boolean dirty;
    private boolean clearArmed;
    private int saveTicks;
    private int nothingFoundTicks;

    public BackupDriveScreen(BackupDriveBlockEntity drive) {
        super(drive.getBlockState().getBlock().getName());
        this.drive = drive;
        show(drive.getRegion());
    }

    private void show(BackupRegion region) {
        for (int axis = 0; axis < 3; axis++) {
            values[axis] = component(region.size(), axis);
            values[3 + axis] = component(region.offset(), axis);
        }
    }

    private static int component(Vec3i vector, int axis) {
        return axis == 0 ? vector.getX() : axis == 1 ? vector.getY() : vector.getZ();
    }

    private BackupRegion region() {
        return new BackupRegion(new BlockPos(values[3], values[4], values[5]), new Vec3i(values[0], values[1], values[2]));
    }

    private boolean isLocked() {
        return drive.getSnapshot() != null;
    }

    @Override
    protected void init() {
        setWindowSize(BACKGROUND.width, BACKGROUND.height);
        super.init();
        clearWidgets();

        for (int i = 0; i < fields.length; i++) {
            int index = i;
            // Without a border, the text starts exactly at the field's position.
            EditBox field = new EditBox(font, wellX(i) + 14, wellY(i) + 5, WELL_WIDTH - 16, 10,
                    Component.translatable(KEY + (i < 3 ? "size" : "offset")).append(" " + AXES[i % 3]));
            field.setBordered(false);
            field.setMaxLength(4);
            field.setFilter(text -> text.matches(index < 3 ? "\\d*" : "-?\\d*"));
            field.setValue(String.valueOf(values[i]));
            field.setResponder(text -> typed(index, text));
            field.setTextColorUneditable(LOCKED_COLOR);
            fields[i] = field;
            addRenderableWidget(field);
        }

        clearButton = button(8, AllIcons.I_TRASH, this::clear);
        centerButton = button(108, AllIcons.I_CENTERED, () -> {
            show(region().centered());
            refreshFields();
            changed();
        });
        previewButton = button(128, AllIcons.I_MTD_SCAN, () -> BackupDrivePreview.toggle(drive, region()));
        saveButton = button(154, AllIcons.I_CONFIG_SAVE, this::save);
        loadButton = button(174, AllIcons.I_PRIORITY_LOW, this::load);
        refreshButtons();
    }

    private IconButton button(int x, AllIcons icon, Runnable action) {
        IconButton button = new IconButton(guiLeft + x, guiTop + BUTTON_Y, icon);
        button.withCallback(action);
        addRenderableWidget(button);
        return button;
    }

    private int wellX(int field) {
        return guiLeft + WELL_X + field % 3 * WELL_PITCH;
    }

    private int wellY(int field) {
        return guiTop + ROW_Y[field / 3];
    }

    private static int min(int field) {
        return field < 3 ? BackupRegion.MIN_SIZE : -BackupRegion.MAX_OFFSET;
    }

    private static int max(int field) {
        return field < 3 ? BackupRegion.MAX_SIZE : BackupRegion.MAX_OFFSET;
    }

    // Input

    private void typed(int field, String text) {
        int value;
        try {
            value = Integer.parseInt(text);
        } catch (NumberFormatException unfinished) {
            fields[field].setTextColor(INVALID_COLOR);
            return;
        }
        boolean valid = value >= min(field) && value <= max(field);
        fields[field].setTextColor(valid ? VALUE_COLOR : INVALID_COLOR);
        if (valid && values[field] != value) {
            values[field] = value;
            changed();
        }
    }

    private void changed() {
        dirty = true;
        BackupDrivePreview.update(region());
    }

    private void refreshFields() {
        for (int i = 0; i < fields.length; i++) {
            String text = String.valueOf(values[i]);
            if (!fields[i].getValue().equals(text)) fields[i].setValue(text);
        }
    }

    /** The field whose well is under the mouse, or -1. */
    private int fieldAt(double mouseX, double mouseY) {
        for (int i = 0; i < fields.length; i++) {
            if (mouseX >= wellX(i) && mouseX < wellX(i) + WELL_WIDTH
                    && mouseY >= wellY(i) && mouseY < wellY(i) + WELL_HEIGHT) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int field = fieldAt(mouseX, mouseY);
        if (field < 0 || isLocked() || scrollY == 0) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        int step = (hasShiftDown() ? 10 : 1) * (int) Math.signum(scrollY);
        fields[field].setValue(String.valueOf(Mth.clamp(values[field] + step, min(field), max(field))));
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (clearArmed && !clearButton.isMouseOver(mouseX, mouseY)) clearArmed = false;
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        int field = fieldAt(mouseX, mouseY);
        setFocused(field < 0 || isLocked() ? null : fields[field]);
        return field >= 0;
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && getFocused() instanceof EditBox) {
            setFocused(null);
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    private void save() {
        if (isLocked()) return;
        dirty = false;
        BackupDrivePacket.send(drive.getBlockPos(), Action.SAVE, region());
        nothingFoundTicks = 0;
        saveTicks = SAVE_ANSWER_TICKS;
    }

    private void load() {
        if (!isLocked()) return;
        BackupDrivePacket.send(drive.getBlockPos(), Action.LOAD, region());
        // The result is shown above the hotbar.
        onClose();
    }

    private void clear() {
        if (!isLocked()) return;
        if (!clearArmed) {
            clearArmed = true;
            return;
        }
        clearArmed = false;
        BackupDrivePacket.send(drive.getBlockPos(), Action.CLEAR, region());
    }

    private void sendRegion() {
        if (!dirty) return;
        dirty = false;
        if (!isLocked()) BackupDrivePacket.send(drive.getBlockPos(), Action.SET_REGION, region());
    }

    @Override
    public void removed() {
        sendRegion();
        super.removed();
    }

    @Override
    public void tick() {
        super.tick();
        if (minecraft.level == null
                || !(minecraft.level.getBlockEntity(drive.getBlockPos()) instanceof BackupDriveBlockEntity current)) {
            onClose();
            return;
        }
        drive = current;
        sendRegion();

        for (int i = 0; i < fields.length; i++) {
            // Unfinished or invalid input goes back to the last valid value.
            if (!fields[i].isFocused() && !fields[i].getValue().equals(String.valueOf(values[i]))) {
                fields[i].setValue(String.valueOf(values[i]));
            }
        }
        if (nothingFoundTicks > 0) nothingFoundTicks--;
        if (saveTicks > 0) {
            if (isLocked()) saveTicks = 0;
            else if (--saveTicks == 0) nothingFoundTicks = MESSAGE_TICKS;
        }
        refreshButtons();
    }

    private void refreshButtons() {
        boolean locked = isLocked();
        if (!locked) clearArmed = false;
        for (EditBox field : fields) {
            field.setEditable(!locked);
            if (locked && field.isFocused()) setFocused(null);
        }
        centerButton.active = !locked;
        saveButton.active = !locked;
        loadButton.active = locked;
        clearButton.active = locked;
        previewButton.green = BackupDrivePreview.isShown(drive);

        centerButton.setToolTip(text("center"));
        previewButton.setToolTip(text(previewButton.green ? "preview_hide" : "preview_show"));
        saveButton.setToolTip(text(locked ? "save_locked" : "save"));
        loadButton.setToolTip(text(locked ? "load" : "load_empty"));
        clearButton.setToolTip(clearArmed ? text("clear_confirm").withStyle(ChatFormatting.RED) : text("clear"));
    }

    private static MutableComponent text(String key, Object... args) {
        return Component.translatable(KEY + key, args);
    }

    // Drawing

    /** No blur, so the preview stays visible behind the menu. */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
    }

    @Override
    protected void renderWindow(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
        BACKGROUND.render(graphics, guiLeft, guiTop);
        graphics.drawString(font, title, guiLeft + (BACKGROUND.width - font.width(title)) / 2, guiTop + 4, 0x54321E, false);

        graphics.drawString(font, text("size"), guiLeft + 9, guiTop + ROW_Y[0] + 5, LABEL_COLOR, false);
        graphics.drawString(font, text("offset"), guiLeft + 9, guiTop + ROW_Y[1] + 5, LABEL_COLOR, false);
        graphics.drawString(font, text("status"), guiLeft + 9, guiTop + STATUS_Y + 5, LABEL_COLOR, false);
        for (int i = 0; i < fields.length; i++) {
            graphics.drawString(font, AXES[i % 3], wellX(i) + 4, wellY(i) + 5, AXIS_COLOR, false);
        }
        drawStatus(graphics);

        GuiGameElement.of(drive.getBlockState())
                .scale(40)
                .rotateBlock(22.5, 45 + drive.getBlockState().getValue(BackupDriveBlock.FACING).toYRot(), 0)
                .at(guiLeft + BACKGROUND.width + 12, guiTop + BACKGROUND.height - 24, 100)
                .render(graphics);
    }

    private void drawStatus(GuiGraphics graphics) {
        Component status;
        int color;
        LinkSnapshot snapshot = drive.getSnapshot();
        if (clearArmed) {
            status = text("status.confirm");
            color = WARNING_COLOR;
        } else if (snapshot != null) {
            status = text("status.stored", snapshot.links().size());
            color = STORED_COLOR;
        } else if (nothingFoundTicks > 0) {
            status = text("nothing_found");
            color = INVALID_COLOR;
        } else {
            status = text("status.empty");
            color = LOCKED_COLOR;
        }
        graphics.drawString(font, status, guiLeft + WELL_X + 4, guiTop + STATUS_Y + 5, color, false);
    }

    @Override
    protected void renderWindowForeground(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
        super.renderWindowForeground(graphics, mouseX, mouseY, partialTicks);
        int field = fieldAt(mouseX, mouseY);
        if (field < 0) return;
        graphics.renderComponentTooltip(font, isLocked()
                ? List.of(text("locked").withStyle(ChatFormatting.GRAY))
                : List.of(fields[field].getMessage(),
                text("range", min(field), max(field)).withStyle(ChatFormatting.GRAY),
                text("scroll").withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC)), mouseX, mouseY);
    }
}
