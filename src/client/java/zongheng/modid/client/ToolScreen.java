package zongheng.modid.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** The same clipped row layout is used for the route inspector and the template workshop. */
abstract class ToolScreen extends Screen {
	static final int INK = 0xff101719, PANEL = 0xff1b272b, TEAL = 0xff64e5cb, GOLD = 0xffffcf74,
		WHITE = 0xffeef3e9, MUTED = 0xffa6bec1, RED = 0xffff8070;
	static final int HEADER = 24, FOOT = 18;
	private record Action(int x, int y, int w, int h, Runnable run) {
		boolean hit(double mx, double my) {
			return mx >= x && mx < x + w && my >= y && my < y + h;
		}
	}

	private final List<Action> actions = new ArrayList<>();
	private final KeyboardPan keyboardPan=new KeyboardPan();
	private TextFieldWidget field;
	private String question;
	private Consumer<String> accept;
	record Command(String name, String keys, Runnable task) {}
	private List<Command> commands;
	private String query="";
	private List<Command> results=List.of();
	private int cursor;
	private int maxScroll, rowY, listTop, listX;
	private boolean inList;
	private long messageUntil;
	private String message = "";
	int mapW, mapH, sideW, scroll, mx, my;
	DrawContext g;
	final SurfaceMesh terrain=new SurfaceMesh();
	final SurfaceModels surfaceModels=new SurfaceModels();
	final BlockMeshes blockMeshes=new BlockMeshes();
	String hint;

	ToolScreen(String title) {
		super(Text.literal(title));
	}

	void invalidateTerrain(net.minecraft.util.math.ChunkPos chunk) { terrain.invalidate(chunk); }

	@Override
	public void removed() {
		keyboardPan.clear();
		terrain.close();
		surfaceModels.close();
		blockMeshes.close();
		super.removed();
	}

	@Override
	public boolean shouldPause() {
		return false;
	}

	@Override
	protected void init() {
		sideW = Math.min(234, Math.max(140, width / 3));
		mapW = width - sideW;
		mapH = height - HEADER - FOOT;
		if (field!=null && commands!=null) searchField(field.getText());
		else if (field != null) input(question, field.getText(), accept);
	}

	void toast(String message) {
		this.message = message;
		messageUntil = System.currentTimeMillis() + 4500;
	}

	@Override
	public final void render(DrawContext context, int mouseX, int mouseY, float delta) {
		g = context;
		surfaceModels.beginFrame();
		actions.clear();
		mx = mouseX;
		my = mouseY;
		hint = "";
		g.fill(0, 0, width, height, INK);
		g.fill(mapW, HEADER, width, height - FOOT, PANEL);
		g.fill(mapW, HEADER, mapW + 1, height - FOOT, 0xff587176);
		g.fill(0, HEADER - 1, width, HEADER, 0xff486166);
		g.fill(0, height - FOOT, width, height - FOOT + 1, 0xff384a50);
		// Golden sleepers and two parallel rails.
		for (int i = 0; i < 4; i++) g.fill(6, 5 + i * 4, 20, 7 + i * 4, GOLD);
		g.fill(8, 4, 10, 20, WHITE);
		g.fill(16, 4, 18, 20, WHITE);
		text("纵横", 24, 8, TEAL);
		draw();
		boolean status = messageUntil > System.currentTimeMillis();
		text(shorten(status ? message : hint, width - 12), 6, height - 12, status ? GOLD : MUTED);
		if (commands!=null) {
			drawSearch(delta);
		} else if (accept != null) {
			actions.clear();
			g.getMatrices().push();
			g.getMatrices().translate(0,0,450);
			g.fill(0, 0, width, height, 0xbd020608);
			int x = width / 2 - 138, y = height / 2 - 39;
			g.fill(x, y, x + 276, y + 78, PANEL);
			g.drawBorder(x, y, 276, 78, TEAL);
			text(shorten(question, 260), x + 8, y + 9, WHITE);
			if (field != null) field.render(g, mx, my, delta);
			if (field != null && question.startsWith("路口名") && !field.getText().isBlank()) {
				int line = y + 81;
				for (String direction : List.of("直行", "左转", "右转")) {
					text(shorten(field.getText().strip() + direction + " × 8", 260), x + 8, line, GOLD);
					line += 12;
				}
			}
			button(x + 8, y + 51, 124, "取消", false, this::dismiss);
			button(x + 144, y + 51, 124, "确定", true, this::commit);
			g.getMatrices().pop();
		}
	}

	abstract void draw();

	void search(List<Command> entries) {
		commands=List.copyOf(entries);
		results=commands;
		query="";
		cursor=0;
		searchField("");
	}

	private int resultCount() { return Math.max(1,Math.min(7,(height-90)/19)); }
	private int searchTop() { return Math.max(3,(height-70-resultCount()*19)/2); }
	private int searchWidth() { return Math.min(344,width-20); }
	private void searchField(String text) {
		int w=searchWidth();
		field=new TextFieldWidget(textRenderer,(width-w)/2+9,searchTop()+22,w-18,18,Text.literal("搜索规划图命令"));
		field.setMaxLength(60);
		field.setText(text);
		field.setFocused(true);
	}

	private void filterCommands() {
		String value=field.getText().strip().toLowerCase(Locale.ROOT);
		if (query.equals(value)) return;
		query=value;
		results=commands.stream().filter(c->(c.name+" "+c.keys).toLowerCase(Locale.ROOT).contains(value)).toList();
		cursor=0;
	}

	private void execute(Command c) {
		dismiss();
		c.task.run();
	}

	private void drawSearch(float delta) {
		filterCommands();
		actions.clear();
		g.getMatrices().push();
		g.getMatrices().translate(0,0,450);
		g.fill(0,0,width,height,0xb3020608);
		int w=searchWidth(),x=(width-w)/2,y=searchTop(),n=Math.max(1,Math.min(resultCount(),results.size())),h=67+n*19;
		g.fill(x,y,x+w,y+h,PANEL);
		g.drawBorder(x,y,w,h,TEAL);
		text("搜索命令",x+9,y+7,TEAL);
		text(results.isEmpty()?"0 项":(cursor+1)+" / "+results.size(),x+w-57,y+7,MUTED);
		field.render(g,mx,my,delta);
		int start=Math.max(0,Math.min(cursor-n/2,results.size()-n));
		if (results.isEmpty()) text("没有匹配的命令",x+10,y+53,MUTED);
		for (int i=start;i<Math.min(results.size(),start+n);i++) {
			var c=results.get(i);
			int t=y+45+(i-start)*19;
			var a=new Action(x+8,t,w-16,18,()->execute(c));
			actions.add(a);
			g.fill(x+8,t,x+w-8,t+18,i==cursor?0xff257064:a.hit(mx,my)?0xff395057:INK);
			int keyWidth=textWidth(c.keys);
			text(shorten(c.name,w-34-keyWidth),x+13,t+5,WHITE);
			text(c.keys,x+w-14-keyWidth,t+5,GOLD);
		}
		text("↑ ↓ 选择    回车执行    Esc 关闭",x+10,y+h-15,MUTED);
		g.getMatrices().pop();
	}

	void text(String s, int x, int y, int color) {
		g.drawTextWithShadow(textRenderer, s, x, y, color);
	}

	int textWidth(String s) { return textRenderer.getWidth(s); }

	String shorten(String s, int w) {
		return textRenderer.getWidth(s) > w ? textRenderer.trimToWidth(s, Math.max(0, w - 8)) + "…" : s;
	}

	void button(int x, int y, int w, String title, boolean on, Runnable run) {
		if (inList && (y >= height - FOOT || y + 18 <= listTop)) return;
		int top = inList ? Math.max(y, listTop) : y;
		int bottom = inList ? Math.min(y + 18, height - FOOT) : y + 18;
		var action = new Action(x, top, w, bottom - top, run);
		boolean hover = action.hit(mx, my);
		g.fill(x, y, x + w, y + 18, hover ? WHITE : 0xff0d1416);
		g.fill(x + 1, y + 1, x + w - 1, y + 17, on ? 0xff257064 : hover ? 0xff49616c : 0xff35474d);
		g.fill(x + 1, y + 1, x + w - 1, y + 2, on ? TEAL : 0xff536970);
		g.fill(x + 1, y + 15, x + w - 1, y + 17, 0x55000000);
		var label = shorten(title, w - 6);
		g.drawCenteredTextWithShadow(textRenderer, label, x + w / 2, y + 5, on ? 0xffcaffef : WHITE);
		if (hover && !title.equals(label)) hint = title;
		actions.add(action);
	}

	void beginRows(int top) {
		inList = true;
		listTop = top;
		rowY = top + 4 - scroll;
		listX = mapW + 6;
		g.enableScissor(mapW + 2, top, width, height - FOOT);
	}

	void endRows() {
		g.disableScissor();
		inList = false;
		int available = height - FOOT - listTop;
		int total = rowY + scroll - listTop + 5;
		maxScroll = Math.max(0, total - available);
		scroll = Math.min(scroll, maxScroll);
		if (maxScroll > 0) {
			int h = Math.max(10, available * available / total);
			int y = listTop + scroll * (available - h) / maxScroll;
			g.fill(width - 3, y, width - 1, y + h, TEAL);
		}
	}

	void label(String s, int color) {
		if (rowY < height - FOOT && rowY + 15 > listTop) {
			text(shorten(s, sideW - 12), listX + 1, rowY + 4, color);
			if (mx >= mapW && my >= rowY && my < rowY + 15) hint = s;
		}
		rowY += 15;
	}

	void progress(int done, int total) {
		if (total <= 0) return;
		int w=sideW-12;
		int pixels=(int)Math.round(w * Math.min(1.0, (double)done/total));
		if (rowY < height - FOOT && rowY + 6 > listTop) {
			g.fill(listX,rowY,listX+w,rowY+5,INK);
			if (pixels>0) g.fill(listX,rowY,listX+pixels,rowY+5,TEAL);
		}
		rowY+=9;
	}

	void paragraph(String s, int color) {
		for (var line : textRenderer.wrapLines(Text.literal(s), sideW - 14)) {
			if (rowY < height - FOOT && rowY + 12 > listTop) {
				g.drawTextWithShadow(textRenderer, line, listX + 1, rowY + 2, color);
			}
			rowY += 12;
		}
		rowY += 3;
	}

	void row(String s, Runnable action) {
		row(s, false, action);
	}

	int rowPosition() { return rowY; }
	int listStart() { return listTop; }

	void row(String s, boolean active, Runnable action) {
		button(listX, rowY, sideW - 12, s, active, action);
		rowY += 20;
	}

	void pair(String a, Runnable left, String b, Runnable right) {
		int w = (sideW - 14) / 2;
		button(listX, rowY, w, a, false, left);
		button(listX + w + 2, rowY, w, b, false, right);
		rowY += 20;
	}

	void input(String title, String current, Consumer<String> onEnter) {
		question = title;
		accept = onEnter;
		field = new TextFieldWidget(textRenderer, width / 2 - 130, height / 2 - 15, 260, 20, Text.literal(title));
		field.setMaxLength(180);
		field.setText(current);
		field.setSelectionEnd(0);
		field.setFocused(true);
	}

	void confirm(String title, Runnable yes) {
		question = title;
		field = null;
		accept = s -> yes.run();
	}

	private void commit() {
		Consumer<String> action = accept;
		String s = field == null ? "" : field.getText().strip();
		dismiss();
		try {
			action.accept(s);
		} catch (IllegalArgumentException e) {
			toast("输入无效 · " + e.getMessage());
		}
	}

	private void dismiss() {
		commands=null;
		results=List.of();
		field = null;
		accept = null;
		actions.clear();
	}

	boolean modal() {
		return accept!=null || commands!=null;
	}

	MapCamera panTarget() { return null; }
	CameraHistory panHistory() { return null; }

	private MapCamera activePanTarget() {
		if (!keyboardPan.active() || modal() || !client.isWindowFocused() || client.getOverlay()!=null
				|| hasControlDown() || hasShiftDown() || hasAltDown()) return null;
		return panTarget();
	}

	boolean panWithKeys() {
		return keyboardPan.update(activePanTarget(),panHistory(),System.nanoTime());
	}

	@Override
	public boolean keyPressed(int key, int scan, int modifiers) {
		if (commands!=null) {
			filterCommands();
			if (key==GLFW.GLFW_KEY_ESCAPE) dismiss();
			else if (key==GLFW.GLFW_KEY_ENTER || key==GLFW.GLFW_KEY_KP_ENTER) {
				if (!results.isEmpty()) execute(results.get(cursor));
			} else if (key==GLFW.GLFW_KEY_UP || key==GLFW.GLFW_KEY_DOWN) {
				if (!results.isEmpty()) cursor=Math.floorMod(cursor+(key==GLFW.GLFW_KEY_UP?-1:1),results.size());
			} else field.keyPressed(key,scan,modifiers);
			return true;
		}
		if (modal()) {
			if (key == GLFW.GLFW_KEY_ESCAPE) dismiss();
			else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) commit();
			else if (field != null) field.keyPressed(key, scan, modifiers);
			return true;
		}
		return keyboardPan.press(panTarget(),key,modifiers,System.nanoTime()) || super.keyPressed(key, scan, modifiers);
	}

	@Override
	public boolean keyReleased(int key,int scan,int modifiers) {
		return keyboardPan.release(activePanTarget(),panHistory(),key,System.nanoTime()) || super.keyReleased(key,scan,modifiers);
	}

	@Override
	public boolean charTyped(char chr, int mods) {
		if (commands!=null && chr==' ' && field.getText().isEmpty()) return true;
		return field != null && field.charTyped(chr, mods);
	}

	@Override
	public boolean mouseClicked(double x, double y, int button) {
		if (button == 0) {
			for (int i = actions.size() - 1; i >= 0; i--) {
				var a = actions.get(i);
				if (!a.hit(x, y)) continue;
				actions.clear();
				client.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.UI_BUTTON_CLICK, 1f));
				a.run.run();
				return true;
			}
			if (field != null) field.mouseClicked(x, y, button);
		}
		return modal();
	}

	@Override
	public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
		if (commands!=null) {
			filterCommands();
			cursor=Math.max(0,Math.min(results.size()-1,cursor-(int)Math.signum(vertical)));
			return true;
		}
		if (modal()) return true;
		if (x < mapW) return false;
		scroll = Math.max(0, Math.min(maxScroll, scroll - (int) Math.round(vertical * 28)));
		return true;
	}
}
