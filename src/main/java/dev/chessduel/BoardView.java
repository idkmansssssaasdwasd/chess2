package dev.chessduel;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A chess board drawn across 8 inventory rows: 4 rows of a custom chest (top) + the player's own
 * 4 inventory rows (bottom). Column 9 of every row is the side panel (clocks, draw, resign...).
 */
final class BoardView {
    static final class Holder implements InventoryHolder {
        final BoardView view;

        Holder(BoardView view) {
            this.view = view;
        }

        @Override
        public Inventory getInventory() {
            return view.top;
        }
    }

    private static final String[] NAMES = {"", "Pawn", "Knight", "Bishop", "Rook", "Queen", "King"};
    private static final String[] W_GLYPH = {"", "\u2659", "\u2658", "\u2657", "\u2656", "\u2655", "\u2654"};
    private static final String[] B_GLYPH = {"", "\u265f", "\u265e", "\u265d", "\u265c", "\u265b", "\u265a"};
    private static final String[] MAT = {"", "CANDLE", "BANNER", "BED", "CONCRETE", "SHULKER_BOX", "GLAZED_TERRACOTTA"};

    final ChessDuelPlugin plugin;
    final Player player;
    final Game game;
    final boolean spectator;
    final boolean whiteBottom;
    final Inventory top;

    private boolean disposed;
    private int selected = -1;
    private List<Move> selMoves = List.of();
    private List<Move> promo;
    private long resignArmed;

    private BoardView(ChessDuelPlugin plugin, Player player, Game game, boolean spectator) {
        this.plugin = plugin;
        this.player = player;
        this.game = game;
        this.spectator = spectator;
        this.whiteBottom = spectator || game.sideOf(player.getUniqueId()) == 1;
        this.top = Bukkit.createInventory(new Holder(this), 36,
                Component.text("\u265f " + game.tc.display + " " + game.tc.label() + " \u2022 " + game.whiteName + " vs " + game.blackName));
    }

    static BoardView open(ChessDuelPlugin plugin, Player p, Game g, boolean spectator) {
        plugin.closeView(p);
        BoardView v = new BoardView(plugin, p, g, spectator);
        plugin.inv().stash(p);
        plugin.views.put(p.getUniqueId(), v);
        g.views.add(v);
        p.openInventory(v.top);
        v.render();
        return v;
    }

    // ------------------------------------------------------------------ lifecycle

    void dispose() {
        if (disposed) return;
        disposed = true;
        game.views.remove(this);
        plugin.views.remove(player.getUniqueId(), this);
        plugin.inv().restore(player);
    }

    /** Called from the inventory-close event. */
    void onClosed() {
        if (disposed) return;
        dispose();
        if (!spectator && !game.over) {
            player.sendMessage(Component.text("Board closed \u2013 your match is still running! ", NamedTextColor.YELLOW)
                    .append(Component.text("[Reopen board]", NamedTextColor.GREEN)
                            .clickEvent(ClickEvent.runCommand("/chessboard"))));
        }
    }

    void clearSelection() {
        selected = -1;
        selMoves = List.of();
        promo = null;
    }

    // ------------------------------------------------------------------ geometry

    private int sqAt(int dr, int col) {
        return whiteBottom ? (7 - dr) * 8 + col : dr * 8 + (7 - col);
    }

    private void setDisplay(int dr, int col, ItemStack it) {
        if (dr < 4) top.setItem(dr * 9 + col, it);
        else player.getInventory().setItem(dr < 7 ? 9 + (dr - 4) * 9 + col : col, it);
    }

    private static boolean hits(Move m, int sq) {
        return (m.to() == sq && m.to() != m.from()) || (m.castle() && m.rookFrom() == sq);
    }

    // ------------------------------------------------------------------ rendering

    void render() {
        if (disposed) return;
        for (int dr = 0; dr < 8; dr++)
            for (int col = 0; col < 8; col++) setDisplay(dr, col, squareItem(sqAt(dr, col)));
        renderSide();
    }

    private ItemStack squareItem(int sq) {
        Position pos = game.pos;
        int pc = pos.b[sq];
        int r = sq / 8, f = sq % 8;
        boolean dark = (r + f) % 2 == 0;
        String coord = Move.sq(sq);

        boolean target = false;
        for (Move m : selMoves) if (hits(m, sq)) target = true;

        if (pc == 0) {
            if (target)
                return U.item(plugin.hintMat, U.t(coord, NamedTextColor.LIGHT_PURPLE), false, U.t("Move here", NamedTextColor.GRAY));
            if (game.last != null && sq == game.last.from())
                return U.item(plugin.lastMat, U.t(coord, NamedTextColor.GOLD), false, U.t("Last move", NamedTextColor.GRAY));
            return U.item(dark ? plugin.darkMat : plugin.lightMat, U.t(coord, NamedTextColor.GRAY), false);
        }

        boolean selectedHere = sq == selected;
        boolean inCheck = Math.abs(pc) == Position.K && (pc > 0) == pos.white && pos.inCheck();
        List<Component> lore = new ArrayList<>();
        lore.add(U.t(coord, NamedTextColor.DARK_GRAY));
        if (selectedHere) lore.add(U.t("Selected", NamedTextColor.GREEN));
        if (target) lore.add(U.t(pc * (pos.white ? 1 : -1) > 0 ? "Castle" : "Capture", NamedTextColor.LIGHT_PURPLE));
        if (inCheck) lore.add(U.t("In check!", NamedTextColor.RED));
        if (game.last != null && sq == game.last.to()) lore.add(U.t("Last move", NamedTextColor.GOLD));
        return pieceItem(pc, selectedHere || target || inCheck, inCheck, lore);
    }

    private ItemStack pieceItem(int pc, boolean glint, boolean red, List<Component> lore) {
        int t = Math.abs(pc);
        boolean w = pc > 0;
        Material m = Material.valueOf((w ? "WHITE_" : "BLACK_") + MAT[t]);
        TextColor c = red ? NamedTextColor.RED : w ? NamedTextColor.WHITE : NamedTextColor.DARK_GRAY;
        Component name = U.bold((w ? W_GLYPH[t] : B_GLYPH[t]) + " " + (w ? "White " : "Black ") + NAMES[t], c);
        return U.item(m, name, glint, lore.toArray(new Component[0]));
    }

    void renderSide() {
        if (disposed) return;
        int topSide = whiteBottom ? -1 : 1;
        int botSide = -topSide;
        setDisplay(0, 8, head(topSide));
        setDisplay(7, 8, head(botSide));

        if (promo != null) {
            int mover = game.pos.white ? 1 : -1;
            int[] types = {Position.Q, Position.R, Position.B, Position.N};
            for (int i = 0; i < 4; i++)
                setDisplay(1 + i, 8, pieceItem(types[i] * mover, true, false,
                        List.of(U.t("Click to promote", NamedTextColor.GREEN))));
        } else {
            Component modeLine = U.t(game.tc.display + " " + game.tc.label() + (game.tc.chess960 ? " (Fischer random)" : ""), NamedTextColor.AQUA);
            setDisplay(1, 8, U.item(game.tc.icon, U.bold(game.tc.display, NamedTextColor.AQUA), game.tc.chess960,
                    modeLine, U.t("Match #" + game.id, NamedTextColor.DARK_GRAY)));
            setDisplay(2, 8, statusItem());
            setDisplay(3, 8, filler());
            setDisplay(4, 8, drawItem());
        }
        setDisplay(5, 8, resignItem());
        setDisplay(6, 8, U.item(Material.BARRIER,
                U.bold(spectator ? "Stop spectating" : "Close board", NamedTextColor.RED), false,
                U.t(spectator ? "Leave this match" : "Your match keeps running", NamedTextColor.GRAY),
                U.t(spectator ? "" : "Reopen with /chessboard", NamedTextColor.GRAY)));
    }

    private ItemStack filler() {
        return U.item(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), false);
    }

    private ItemStack head(int side) {
        boolean toMove = !game.over && game.pos.white == (side == 1);
        long rem = game.remaining(side);
        TextColor cc = !game.tc.timed() ? NamedTextColor.GRAY
                : rem < 10_000 && toMove ? NamedTextColor.RED : toMove ? NamedTextColor.GREEN : NamedTextColor.GRAY;
        ItemStack it = new ItemStack(Material.PLAYER_HEAD);
        UUID id = game.uuid(side);
        it.editMeta(SkullMeta.class, m -> {
            m.setOwningPlayer(Bukkit.getOfflinePlayer(id));
            m.displayName(U.bold(game.name(side), NamedTextColor.WHITE)
                    .append(U.t("   \u23f1 " + game.clockText(side), cc)));
            m.lore(List.of(U.t(side == 1 ? "Playing White" : "Playing Black", NamedTextColor.GRAY),
                    U.t(toMove ? "\u25b6 To move" : "", NamedTextColor.YELLOW)));
            if (toMove) m.setEnchantmentGlintOverride(true);
        });
        return it;
    }

    private ItemStack statusItem() {
        if (game.over) return U.item(Material.WRITTEN_BOOK, U.bold("Match over", NamedTextColor.GOLD), true,
                U.t(game.resultText, NamedTextColor.YELLOW));
        int mover = game.pos.white ? 1 : -1;
        int mine = spectator ? 0 : game.sideOf(player.getUniqueId());
        Component head;
        if (spectator) head = U.bold((mover == 1 ? "White" : "Black") + " to move", NamedTextColor.WHITE);
        else if (mine == mover) head = U.bold("Your turn", NamedTextColor.GREEN);
        else head = U.bold("Opponent's turn", NamedTextColor.GRAY);
        List<Component> lore = new ArrayList<>();
        if (game.pos.inCheck()) lore.add(U.bold("Check!", NamedTextColor.RED));
        lore.add(U.t(game.last == null ? "No moves yet" : "Last: " + game.last.label(), NamedTextColor.GRAY));
        lore.add(U.t("Move " + game.pos.fullmove, NamedTextColor.DARK_GRAY));
        if (game.plies < 2 && game.tc.timed()) lore.add(U.t("Clock starts after each side's first move", NamedTextColor.DARK_GRAY));
        return U.item(Material.PAPER, head, false, lore.toArray(new Component[0]));
    }

    private ItemStack drawItem() {
        if (spectator || game.over) return filler();
        int mine = game.sideOf(player.getUniqueId());
        if (game.drawOfferBy == 0)
            return U.item(Material.YELLOW_CONCRETE, U.bold("Offer draw", NamedTextColor.YELLOW), false);
        if (game.drawOfferBy == mine)
            return U.item(Material.YELLOW_CONCRETE, U.bold("Cancel draw offer", NamedTextColor.YELLOW), true);
        return U.item(Material.LIME_CONCRETE, U.bold("Accept draw", NamedTextColor.GREEN), true,
                U.t("Your opponent offered a draw", NamedTextColor.GRAY));
    }

    private ItemStack resignItem() {
        if (spectator || game.over) return filler();
        boolean armed = System.currentTimeMillis() - resignArmed < 5000;
        return U.item(Material.RED_CONCRETE, U.bold(armed ? "Click again to resign" : "Resign", NamedTextColor.RED), armed);
    }

    // ------------------------------------------------------------------ input

    void click(int dr, int col) {
        if (disposed) return;
        if (col == 8) {
            control(dr);
            return;
        }
        if (spectator || game.over) return;
        if (promo != null) {
            clearSelection();
            render();
            return;
        }
        int side = game.sideOf(player.getUniqueId());
        if (!game.isTurn(side)) {
            player.sendActionBar(Component.text("It's not your turn", NamedTextColor.RED));
            return;
        }
        int sq = sqAt(dr, col);
        int pc = game.pos.b[sq];
        if (selected != -1) {
            List<Move> matches = new ArrayList<>();
            for (Move m : selMoves) if (hits(m, sq)) matches.add(m);
            if (!matches.isEmpty()) {
                if (matches.size() > 1 && matches.get(0).promo() != 0) {
                    promo = matches;
                    renderSide();
                    return;
                }
                Move m = matches.get(0);
                clearSelection();
                game.play(player.getUniqueId(), m);
                return;
            }
        }
        if (pc * side > 0 && sq != selected) {
            selected = sq;
            List<Move> mv = new ArrayList<>();
            for (Move m : game.legal) if (m.from() == sq) mv.add(m);
            selMoves = mv;
        } else clearSelection();
        render();
    }

    private void control(int dr) {
        if (promo != null && dr >= 1 && dr <= 4) {
            int type = new int[]{Position.Q, Position.R, Position.B, Position.N}[dr - 1];
            for (Move m : promo) {
                if (m.promo() == type) {
                    clearSelection();
                    game.play(player.getUniqueId(), m);
                    return;
                }
            }
            return;
        }
        switch (dr) {
            case 4 -> {
                if (!spectator && !game.over) game.drawAction(player.getUniqueId());
            }
            case 5 -> {
                if (spectator || game.over) return;
                long now = System.currentTimeMillis();
                if (now - resignArmed < 5000) {
                    resignArmed = 0;
                    game.resign(player.getUniqueId());
                } else {
                    resignArmed = now;
                    renderSide();
                }
            }
            case 6 -> Bukkit.getScheduler().runTask(plugin, () -> player.closeInventory());
            default -> {
            }
        }
    }
}
