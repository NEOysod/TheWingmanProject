package wingman;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.WeaponAPI.AIHints;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.HullModSpecAPI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import java.awt.Color;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Map.Entry;
import org.lwjgl.opengl.GL11;
import wingman.net.RefitData;
import wingman.net.RefitPlan;
import wingman.net.RefitRequest;
import wingman.net.RefitResult;
import wingman.net.Roster;

/**
 * Friend refit, joiner side: the refit screen, drawn as the lobby's third page (LobbyScreen.REFIT) with the
 * lobby's own drawing helpers, made for the mouse. Left: the ship with the new loadout and a ring on each slot
 * (click one to choose it), the totals and anything that stops the refit. Middle: a tile for each weapon slot,
 * fighter bay, vents, capacitors and hull mod, with its picture. Right: for the marked tile, cards of what can go
 * in it (from the host's cargo, storage or a market, filtered by tabs), or buttons for what can be done with it.
 * Bottom: SEND TO HOST, START OVER, BACK. The mouse wheel scrolls the tiles and the cards. Keys still work.
 *
 * What it shows comes from the host (RefitData); the totals and problems are worked out as the host will
 * (RefitPlan), and the host checks everything again before asking its player. See docs/FRIEND_REFIT_DESIGN.md.
 */
final class RefitScreen {
   private final LobbyScreen ui;
   static final int NOTHING = 0;
   static final int CLOSE = 1;
   static final int SEND = 2;
   /** G: refit this ship in the game's own refit screen instead (see GameRefit). */
   static final int GAME_REFIT = 3;
   /** SET GROUPS NOW: the weapon groups as planned, sent on their own (groupsNow()). */
   static final int GROUPS_NOW = 4;
   private RefitRequest req;
   private RefitData data;
   private int rowAt = -1;
   private int optAt;
   private int rowScroll;
   private int cardScroll;
   private boolean typingNote;
   /** Typing the ship's new name (in the NOTE row's panel). */
   private boolean typingName;
   /** The ship picture's zoom (1: the ship fits; 0.5 to 3), and where the picture is (for the mouse wheel). */
   private float zoom = 1f;
   private float[] pictureArea;
   static final float ZOOM_MIN = 0.5f, ZOOM_MAX = 3f;
   private static final int B_ZOOM_OUT = 25, B_ZOOM_IN = 26, B_ZOOM_FIT = 27;
   private static final int B_NAME = 23, B_NAME_BACK = 24;
   /** Typing the officer's first (1) or last (2) name; the portrait page shown. */
   private int typingOfficer;
   private int portraitPage = -1;
   private float[] portraitArea;
   private static final int B_FIRST = 28, B_LAST = 29, B_PORTRAIT = 30, B_PORT_PREV = 31, B_PORT_NEXT = 32, B_OFFICER_BACK = 33;
   private boolean typingSearch;
   private String search = "";
   private String tab = "";
   private String status = "";
   private Color statusColor = Panel.DIM;
   private long savedAt;
   private boolean savedView;
   private static final int SLOT = 0;
   private static final int BAY = 1;
   private static final int VENTS = 2;
   private static final int CAPS = 3;
   private static final int MOD = 4;
   private static final int ADD_MOD = 5;
   private static final int NOTE = 6;
   private static final int HEAD = 7;
   /** The weapon groups tile (and its editor on the right). */
   private static final int GROUPS = 8;
   /** A loadout selector's row (id: its index in data.loadouts). */
   private static final int LOADOUT = 9;
   /** Buttons LOADOUT_PICK + n pick option n of the marked loadout. */
   private static final int LOADOUT_PICK = 1000;
   /** Weapon groups editor: a weapon's box for a group, a group's fire mode, its autofire; and AUTO-ARRANGE. */
   private static final int H_GCELL = 8, H_GMODE = 9, H_GAUTO = 10, B_ARRANGE = 21, B_GROUPS_NOW = 22;
   private float[] groupArea;
   private int groupScroll;
   private final Set<String> folded = new HashSet<>();
   /** The screen is short: the ship's picture is smaller, and the stats were folded once (see ship()). */
   private boolean compact, compactFolded;
   private boolean availableOnly = true;
   private int shownMax = 20;
   /** Refit Filters' rows over the weapon and wing cards (RefitFilter): folded or not (folded at first on a short
    *  screen), the stat slider's track as last drawn (x, width) and which end of it the mouse is dragging (1 low, 2 high). */
   private boolean filtersFolded, filtersFoldSet;
   private float[] sliderTrack;
   private int sliderDrag;
   /** A click on the filter rows: index F_TOGGLE + n a toggle, F_STAT + n a slider stat, F_SORT + n a sort, and the rest. */
   private static final int H_FILTER = 11;
   private static final int F_TOGGLE = 0, F_STAT = 100, F_SORT = 200, F_SLIDER = 300, F_FOLD = 301, F_RESET = 302, F_TAG = 400;
   /** The TAGS chips drawn this frame, by index (F_TAG + i). */
   private final List<String> tagChips = new ArrayList<String>();
   private static final String SMALL = "graphics/fonts/orbitron12condensed.fnt";
   private static final int PAGE = 20;
   private List<RefitScreen.Option> cached;
   private String cachedFor = "";
   private RefitData cachedData;
   private static final int H_ROW = 0;
   private static final int H_CARD = 1;
   private static final int H_TAB = 2;
   private static final int H_RING = 3;
   private static final int H_BUTTON = 4;
   private static final int B_SEND = 0;
   private static final int B_RESET = 1;
   private static final int B_BACK = 2;
   private static final int B_DEST = 3;
   private static final int B_UNDO = 4;
   private static final int B_MINUS5 = 5;
   private static final int B_MINUS = 6;
   private static final int B_PLUS = 7;
   private static final int B_PLUS5 = 8;
   private static final int B_OFF = 9;
   private static final int B_BUILD = 10;
   private static final int B_NOTE = 11;
   private static final int B_CLEAR = 12;
   private static final int B_SEARCH = 13;
   private static final int B_SEARCH_CLEAR = 14;
   private static final int B_MORE = 15;
   private static final int B_WHOLE = 16;
   private static final int B_SAVED = 17;
   private static final int B_SAVE = 18;
   private static final int B_WISH_MISSING = 19;
   private static final int B_SAVED_CLOSE = 20;
   private static final int SLOT_BASE = 100;
   private static final int SAVE_HERE = 0;
   private static final int LOAD = 1;
   private static final int DELETE = 2;
   private static final int WISH = 3;
   private static final int H_WISH_CARD = 5;
   private static final int H_WISH_LINE = 6;
   private static final int H_FOLD = 7;
   private int moreLeft;
   private int maxCardScroll;
   private final List<RefitScreen.Hit> hits = new ArrayList<>();
   private float[] tileArea;
   private float[] cardArea;
   private int tilesShown = 10;
   private static final Color CYAN = LobbyScreen.TITLE;
   private static final Color TILE = new Color(255, 255, 255, 10);
   private static final Color TILE_OVER = new Color(120, 210, 255, 30);
   private static final Color TILE_MARKED = new Color(120, 210, 255, 55);
   private static final Color ICON_BACK = new Color(255, 255, 255, 16);
   private static final Color BAR = new Color(4, 7, 12, 220);

   RefitScreen(LobbyScreen var1) {
      this.ui = var1;
   }

   void setData(RefitData var1) {
      if (var1 == null) {
         this.data = null;
      } else {
         if (this.req == null || !this.req.memberId.equals(var1.memberId)) {
            this.saveDraft();
            RefitRequest var2 = Drafts.get(var1.memberId);
            if (var2 != null) {
               this.reset(var1);
               this.req = var2;
               this.status = "Your saved plan for this ship. Anything not available here is listed on the left.";
               this.statusColor = Panel.DIM;
            } else {
               this.reset(var1);
            }
         }

         this.data = var1;
      }
   }

   /** A status line of our own (for the refit in the game's screen). */
   void say(String text, Color color) {
      this.status = text;
      this.statusColor = color;
   }

   /** Load a plan made elsewhere (the game's refit screen) for the ship shown, to check and send. */
   void load(RefitRequest r, String why) {
      if (this.data == null || r == null || !this.data.memberId.equals(r.memberId)) return;
      this.reset(this.data);
      this.req = r;
      this.status = why;
      this.statusColor = Panel.GOOD;
   }

   void saveDraft() {
      if (this.req != null) {
         Drafts.put(
            this.req,
            this.data != null && this.data.memberId.equals(this.req.memberId) && new RefitPlan(this.data, this.req).isEmpty() && this.req.note.isEmpty()
         );
      }
   }

   private void reset(RefitData var1) {
      this.req = new RefitRequest();
      this.req.memberId = var1.memberId;
      this.req.vents = var1.vents;
      this.req.caps = var1.caps;
      this.rowAt = -1;
      this.optAt = 0;
      this.rowScroll = 0;
      this.cardScroll = 0;
      this.typingNote = false;
      this.typingName = false;
      this.typingOfficer = 0;
      this.portraitPage = -1;
      this.tab = "";
   }

   void clear() {
      this.saveDraft();
      this.req = null;
      this.data = null;
      this.status = "";
      this.typingNote = false;
      this.typingName = false;
      this.typingOfficer = 0;
   }

   void onResult(RefitResult var1) {
      switch (var1.status) {
         case 0:
            this.statusColor = Panel.GOOD;
            break;
         case 1:
            this.statusColor = Panel.GOOD;
            if (this.req != null) {
               Drafts.forget(this.req.memberId);
            }

            this.req = null;
            this.data = null;
            break;
         case 2:
            this.statusColor = Panel.WARN;
            break;
         case 5: // the groups are on the ship now: no longer part of the plan
            this.statusColor = Panel.GOOD;
            if (this.req != null) {
               this.req.groups = null;
            }
            break;
         default:
            this.statusColor = Panel.BAD;
      }

      this.status = var1.text;
   }

   /** The weapon groups as planned, on their own, to be set on the ship at once (the host answers GROUPS_SET). */
   RefitRequest groupsNow() {
      RefitRequest var1 = new RefitRequest();
      var1.memberId = this.req.memberId;
      var1.vents = this.data.vents;
      var1.caps = this.data.caps;
      var1.groups = this.req.groups;
      var1.groupsNow = true;
      this.status = "Setting the weapon groups...";
      this.statusColor = Panel.DIM;
      return var1;
   }

   RefitRequest request() {
      RefitPlan var1 = this.plan();
      this.req.expectCredits = var1.net();
      this.req.expectStoryPoints = var1.storyPoints;
      this.status = "Sending...";
      this.statusColor = Panel.DIM;
      return this.req;
   }

   private RefitPlan plan() {
      return this.plan(this.req);
   }

   private RefitPlan plan(RefitRequest var1) {
      this.estimateCosts(var1);
      return new RefitPlan(this.data, var1, new FriendRefit.Names(this.data));
   }

   private void estimateCosts(RefitRequest var1) {
      if (this.data != null && var1 != null) {
         for (RefitRequest.Change var3 : var1.changes) {
            if (!var3.item.isEmpty()) {
               String var4 = RefitData.key(var3.wing ? 1 : 0, var3.item);
               if (!this.data.opCosts.containsKey(var4)) {
                  try {
                     float var5 = var3.wing
                        ? Global.getSettings().getFighterWingSpec(var3.item).getOpCost(null)
                        : Global.getSettings().getWeaponSpec(var3.item).getOrdnancePointCost(null);
                     this.data.opCosts.put(var4, Math.round(var5));
                  } catch (Throwable var7) {
                  }

                  if (!this.data.values.containsKey(var4)) {
                     try {
                        this.data
                           .values
                           .put(
                              var4,
                              var3.wing
                                 ? Global.getSettings().getFighterWingSpec(var3.item).getBaseValue()
                                 : Global.getSettings().getWeaponSpec(var3.item).getBaseValue()
                           );
                     } catch (Throwable var6) {
                     }
                  }
               }
            }
         }
      }
   }

   private RefitRequest forHere(RefitRequest var1) {
      RefitRequest var2;
      try {
         var2 = RefitRequest.decode(var1.encode());
      } catch (Throwable var6) {
         return null;
      }

      var2.memberId = this.data.memberId;

      for (RefitRequest.Change var4 : var2.changes) {
         if (!var4.item.isEmpty()) {
            var4.from = "any";
         }

         boolean var5 = "cargo".equals(var4.to)
            || "storage".equals(var4.to) && this.data.hasStorage
            || this.data.market(var4.to) != null && this.data.market(var4.to).usable;
         if (!var5) {
            var4.to = "cargo";
         }
      }

      return var2;
   }

   private void saveTo(int var1) {
      if (this.plan().isEmpty() && this.req.note.isEmpty()) {
         this.status = "Nothing is changed yet: there is nothing to save.";
         this.statusColor = Panel.WARN;
      } else {
         SavedRefits.put(this.data.memberId, var1, this.req);
         this.status = "Saved as refit " + var1 + " of this ship.";
         this.statusColor = Panel.GOOD;
      }
   }

   private void load(int var1) {
      SavedRefits.Saved var2 = SavedRefits.get(this.data.memberId, var1);
      RefitRequest var3 = var2 == null ? null : this.forHere(var2.request);
      if (var3 == null) {
         this.status = "That saved refit can't be read.";
         this.statusColor = Panel.BAD;
      } else {
         this.req = var3;
         this.tidy();
         int var4 = this.plan().wantedCount();
         this.status = "Loaded saved refit "
            + var1
            + "."
            + (
               var4 > 0
                  ? " " + var4 + " item" + (var4 == 1 ? " isn't" : "s aren't") + " to be had here: add " + (var4 == 1 ? "it" : "them") + " to your wish list."
                  : ""
            );
         this.statusColor = var4 > 0 ? Panel.WARN : Panel.GOOD;
         this.savedView = false;
      }
   }

   private void wishFor(RefitPlan var1) {
      if (var1.wanted.isEmpty()) {
         this.status = "Everything in it is to be had here.";
         this.statusColor = Panel.DIM;
      } else {
         WishView.add(var1.wanted);
         int var2 = var1.wantedCount();
         this.status = var2
            + " item"
            + (var2 == 1 ? "" : "s")
            + " added to your wish list. The host is told when they dock where "
            + (var2 == 1 ? "it is" : "they are")
            + " for sale.";
         this.statusColor = Panel.GOOD;
      }
   }

   private ShipHullSpecAPI hull() {
      try {
         return Global.getSettings().getHullSpec(this.data.hullId);
      } catch (Throwable var2) {
         return null;
      }
   }

   private static boolean changeable(WeaponSlotAPI var0) {
      return var0.isWeaponSlot() && !var0.isBuiltIn() && !var0.isDecorative() && !var0.isSystemSlot() && !var0.isHidden() && !var0.isStationModule();
   }

   private List<String> slots() {
      ArrayList var1 = new ArrayList();
      final ShipHullSpecAPI var2 = this.hull();
      if (var2 != null) {
         for (WeaponSlotAPI var4 : var2.getAllWeaponSlotsCopy()) {
            try {
               if (changeable(var4) && this.data.loadoutOwning(var4.getId()) == null) { // (a loadout's slots: picked by its selector)
                  var1.add(var4.getId());
               }
            } catch (Throwable var6) {
            }
         }
      } else {
         for (String var7 : this.data.fitSlots) {
            if (this.data.loadoutOwning(var7) == null) {
               var1.add(var7);
            }
         }
      }

      Collections.sort(var1, new Comparator<String>() {
         public int compare(String var1, String var2x) {
            int var3 = RefitScreen.size(var2, var2x) - RefitScreen.size(var2, var1);
            return var3 != 0 ? var3 : var1.compareTo(var2x);
         }
      });
      return var1;
   }

   private static int size(ShipHullSpecAPI var0, String var1) {
      try {
         return var0.getWeaponSlotAPI(var1).getSlotSize().ordinal();
      } catch (Throwable var3) {
         return 0;
      }
   }

   private static String groupOf(List<RefitScreen.Row> var0, int var1) {
      for (int var2 = var1; var2 >= 0; var2--) {
         if (((RefitScreen.Row)var0.get(var2)).kind == 7) {
            return ((RefitScreen.Row)var0.get(var2)).id;
         }
      }

      return "";
   }

   private boolean hidden(List<RefitScreen.Row> var1, int var2) {
      return ((RefitScreen.Row)var1.get(var2)).kind != 7 && this.folded.contains("t:" + groupOf(var1, var2));
   }

   private float foldHead(String var1, String var2, String var3, float var4, float var5, float var6) {
      boolean var7 = this.folded.contains(var1);
      String var8 = (var7 ? "[+]  " : "[-]  ") + var2 + (var7 && var3 != null && !var3.isEmpty() ? "   -   " + var3 : "");
      float var9 = Style.section(var8, var4, var5, var6);
      this.hits.add(new RefitScreen.Hit(var4, var9, var6, var5 - var9, 7, 0, var1));
      return var9;
   }

   private boolean isFolded(String var1) {
      return this.folded.contains(var1);
   }

   private List<RefitScreen.Row> rows() {
      ArrayList var1 = new ArrayList();
      var1.add(new RefitScreen.Row(7, "WEAPONS"));

      for (String var3 : this.slots()) {
         var1.add(new RefitScreen.Row(0, var3));
      }

      if (!this.data.wings.isEmpty()) {
         var1.add(new RefitScreen.Row(7, "FIGHTER BAYS"));

         for (int var4 = 0; var4 < this.data.wings.size(); var4++) {
            var1.add(new RefitScreen.Row(1, String.valueOf(var4)));
         }
      }

      if (!this.data.loadouts.isEmpty()) {
         var1.add(new RefitScreen.Row(7, "LOADOUT"));

         for (int var5 = 0; var5 < this.data.loadouts.size(); var5++) {
            var1.add(new RefitScreen.Row(LOADOUT, String.valueOf(var5)));
         }
      }

      var1.add(new RefitScreen.Row(7, "WEAPON GROUPS"));
      var1.add(new RefitScreen.Row(GROUPS, ""));
      var1.add(new RefitScreen.Row(7, "FLUX"));
      var1.add(new RefitScreen.Row(2, ""));
      var1.add(new RefitScreen.Row(3, ""));
      var1.add(new RefitScreen.Row(7, "HULL MODS"));

      // built into the hull by its design (D-hulls' d-mods among them): not in the host's lists, which hold what the
      // variant adds; shown so a ship's d-mods can be seen, never offered to add, take off or build in
      for (String var8b : this.hullBuiltIns()) {
         if (!hiddenMod(var8b) && !this.data.sMods.contains(var8b) && !this.data.permaMods.contains(var8b) && !this.data.hullmods.contains(var8b)) {
            var1.add(new RefitScreen.Row(4, var8b));
         }
      }

      for (String var9 : this.data.sMods) {
         if (!hiddenMod(var9)) {
            var1.add(new RefitScreen.Row(4, var9));
         }
      }

      for (String var10 : this.data.permaMods) {
         if (!hiddenMod(var10)) {
            var1.add(new RefitScreen.Row(4, var10));
         }
      }

      for (String var11 : this.data.hullmods) {
         // (a mod's loadout selectors are hidden hull mods: they have LOADOUT rows of their own)
         if (!hiddenMod(var11) && this.data.loadoutOf(var11) == null) {
            var1.add(new RefitScreen.Row(4, var11));
         }
      }

      for (String var12 : this.req.addMods) {
         if (this.data.loadoutOf(var12) == null) {
            var1.add(new RefitScreen.Row(4, var12));
         }
      }

      var1.add(new RefitScreen.Row(5, ""));
      var1.add(new RefitScreen.Row(7, this.data.shipName.isEmpty() ? "NOTE" : "NAME AND NOTE"));
      var1.add(new RefitScreen.Row(6, ""));
      return var1;
   }

   private int builtInWings() {
      try {
         ShipHullSpecAPI var1 = this.hull();
         return var1 == null ? 0 : var1.getBuiltInWings().size();
      } catch (Throwable var2) {
         return 0;
      }
   }

   private RefitScreen.Row marked(List<RefitScreen.Row> var1) {
      if (this.rowAt < 0 || this.rowAt >= var1.size() || ((RefitScreen.Row)var1.get(this.rowAt)).kind == 7) {
         this.rowAt = -1;

         for (int var2 = 0; var2 < var1.size(); var2++) {
            if (((RefitScreen.Row)var1.get(var2)).kind != 7) {
               this.rowAt = var2;
               break;
            }
         }
      }

      return this.rowAt < 0 ? null : (RefitScreen.Row)var1.get(this.rowAt);
   }

   private void mark(List<RefitScreen.Row> var1, int var2) {
      if (var2 >= 0 && var2 < var1.size() && ((RefitScreen.Row)var1.get(var2)).kind != 7) {
         this.folded.remove("t:" + groupOf(var1, var2));
         if (var2 != this.rowAt) {
            this.optAt = 0;
            this.cardScroll = 0;
            this.tab = "";
            int var3 = this.rowAt >= 0 && this.rowAt < var1.size() ? ((RefitScreen.Row)var1.get(this.rowAt)).kind : -1;
            if (var3 != ((RefitScreen.Row)var1.get(var2)).kind) {
               this.search = "";
               this.typingSearch = false;
            }
         }

         this.rowAt = var2;
         this.typingNote = ((RefitScreen.Row)var1.get(var2)).kind == 6;
      }
   }

   private List<RefitScreen.Option> options(RefitScreen.Row var1, FriendRefit.Names var2, boolean var3) {
      if (var3 && var1 != null) {
         String var4 = var1.kind
            + "|"
            + var1.id
            + "|"
            + this.search
            + "|"
            + this.tab
            + "|"
            + this.availableOnly
            + "|"
            + this.req.addMods
            + "|"
            + this.req.changes.size()
            + "|"
            + (var1.kind == 0 || var1.kind == 1 ? RefitFilter.of(var1.kind == 1).signature() : "");
         if (this.cached == null || this.cachedData != this.data || !var4.equals(this.cachedFor)) {
            if (!var4.equals(this.cachedFor)) {
               this.shownMax = 20;
            }

            this.cached = this.build(var1, var2, true);
            this.cachedFor = var4;
            this.cachedData = this.data;
         }

         return this.cached;
      } else {
         return this.build(var1, var2, var3);
      }
   }

   private List<RefitScreen.Option> build(RefitScreen.Row var1, final FriendRefit.Names var2, boolean var3) {
      List<RefitScreen.Option> var4 = new ArrayList<RefitScreen.Option>();
      if (var1 == null) {
         return var4;
      } else {
         if (var1.kind != 0 && var1.kind != 1) {
            if (var1.kind == 5) {
               List<String> var13 = new ArrayList<String>();
               Iterator var15 = this.data.knownHullmods.iterator();

               label125:
               while (true) {
                  String var19;
                  while (true) {
                     if (!var15.hasNext()) {
                        Collections.sort(var13, new Comparator<String>() {
                           public int compare(String var1, String var2x) {
                              return var2.mod(var1).compareToIgnoreCase(var2.mod(var2x));
                           }
                        });

                        for (String var20 : var13) {
                           var4.add(new RefitScreen.Option(var20, "", 0, 0.0F, true));
                        }
                        break label125;
                     }

                     var19 = (String)var15.next();
                     if (!this.data.hullmods.contains(var19)
                        && !this.data.sMods.contains(var19)
                        && !this.data.permaMods.contains(var19)
                        && !this.req.addMods.contains(var19)) {
                        try {
                           HullModSpecAPI var21 = Global.getSettings().getHullModSpec(var19);
                           if (!var21.isHidden() && !var21.isHiddenEverywhere() && (this.hull() == null || !this.hull().getBuiltInMods().contains(var19))) {
                              break;
                           }
                        } catch (Throwable var11) {
                        }
                     }
                  }

                  var13.add(var19);
               }
            }
         } else {
            if (var1.kind == 1 && Integer.parseInt(var1.id) < this.builtInWings()) {
               return var4;
            }

            var4.add(new RefitScreen.Option(null, "", 0, 0.0F, true));
            WeaponSlotAPI var5 = null;
            if (var1.kind == 0) {
               try {
                  var5 = this.hull().getWeaponSlotAPI(var1.id);
               } catch (Throwable var10) {
               }
            }

            List<RefitScreen.Option> var6 = new ArrayList<RefitScreen.Option>();
            this.addFrom(var6, this.data.cargo, "cargo", null, var1, var5);
            if (this.data.hasStorage) {
               this.addFrom(var6, this.data.storage, "storage", null, var1, var5);
            }

            for (RefitData.Market var8 : this.data.markets) {
               this.addFrom(var6, var8.stock, var8.id, var8, var1, var5);
            }

            Collections.sort(var6, new Comparator<RefitScreen.Option>() {
               public int compare(RefitScreen.Option var1, RefitScreen.Option var2x) {
                  if (var1.usable != var2x.usable) {
                     return var1.usable ? -1 : 1;
                  } else {
                     int var3 = var2.item(var1.key).compareToIgnoreCase(var2.item(var2x.key));
                     return var3 != 0 ? var3 : Float.compare(var1.price, var2x.price);
                  }
               }
            });

            for (RefitScreen.Option var9 : var6) {
               if (!var3 || this.tab.isEmpty() || this.tab.equals(var9.from)) {
                  var4.add(var9);
               }
            }
         }

         if (var3 && !this.availableOnly && this.tab.isEmpty()) {
            this.addWholeGame(var4, var1, var2);
         }

         if (var3 && !this.search.trim().isEmpty()) {
            ArrayList var12 = new ArrayList();

            for (RefitScreen.Option var17 : var4) {
               if (var17.key == null || this.matches(var17, var1, var2)) {
                  var12.add(var17);
               }
            }

            var4 = var12;
         }

         if (var3 && (var1.kind == 0 || var1.kind == 1)) {
            var4 = this.filterAndSort(var4, var1, var2);
         }

         return var4;
      }
   }

   private void addWholeGame(List<RefitScreen.Option> var1, RefitScreen.Row var2, FriendRefit.Names var3) {
      HashSet var4 = new HashSet();

      for (RefitScreen.Option var6 : var1) {
         if (var6.key != null) {
            var4.add(var6.key);
         }
      }

      ArrayList var14 = new ArrayList();
      String var15 = "hide_in_codex";

      try {
         if (var2.kind == 0) {
            WeaponSlotAPI var7 = null;

            try {
               var7 = this.hull().getWeaponSlotAPI(var2.id);
            } catch (Throwable var12) {
            }

            for (WeaponSpecAPI var9 : Global.getSettings().getAllWeaponSpecs()) {
               String var10 = RefitData.key(0, var9.getWeaponId());
               if (!var4.contains(var10) && !var9.hasTag(var15) && !var9.getAIHints().contains(AIHints.SYSTEM) && (var7 == null || var7.weaponFits(var9))) {
                  RefitScreen.Option var11 = new RefitScreen.Option(var10, "", 0, 0.0F, false);
                  var11.elsewhere = true;
                  var11.name = var9.getWeaponName();
                  var14.add(var11);
               }
            }
         } else if (var2.kind == 1) {
            for (FighterWingSpecAPI var18 : Global.getSettings().getAllFighterWingSpecs()) {
               String var20 = RefitData.key(1, var18.getId());
               if (!var4.contains(var20) && !var18.hasTag(var15)) {
                  RefitScreen.Option var22 = new RefitScreen.Option(var20, "", 0, 0.0F, false);
                  var22.elsewhere = true;
                  var22.name = var18.getWingName();
                  var14.add(var22);
               }
            }
         } else if (var2.kind == 5) {
            for (HullModSpecAPI var19 : Global.getSettings().getAllHullModSpecs()) {
               String var21 = var19.getId();
               if (!var4.contains(var21)
                  && !var19.isHidden()
                  && !var19.isHiddenEverywhere()
                  && !var19.hasTag(var15)
                  && !var19.hasTag("dmod")
                  && !this.data.hullmods.contains(var21)
                  && !this.data.sMods.contains(var21)
                  && !this.data.permaMods.contains(var21)
                  && (this.hull() == null || !this.hull().getBuiltInMods().contains(var21))) {
                  RefitScreen.Option var23 = new RefitScreen.Option(var21, "", 0, 0.0F, false);
                  var23.elsewhere = true;
                  var23.name = var19.getDisplayName();
                  var14.add(var23);
               }
            }
         }
      } catch (Throwable var13) {
      }

      Collections.sort(var14, new Comparator<RefitScreen.Option>() {
         public int compare(RefitScreen.Option var1, RefitScreen.Option var2) {
            return String.valueOf(var1.name).compareToIgnoreCase(String.valueOf(var2.name));
         }
      });
      var1.addAll(var14);
   }

   /** Each item's design type and mod, for the search (worked out once). */
   private static final Map<String, String> designs = new java.util.HashMap<String, String>();

   private static String design(String key, boolean hullMod) {
      String k = (hullMod ? "m|" : "") + key, d = designs.get(k);
      if (d == null) {
         if (designs.size() > 3000) designs.clear();
         d = RefitFilter.designOf(key, hullMod).toLowerCase();
         designs.put(k, d);
      }
      return d;
   }

   /**
    * Every word searched for is in the item's name or id, its design type or mod (as Refit Filters searches), or its
    * tags (RefitFilter.tagsOf: "pd", "kinetic", "strike", a mod's name...); a word starting with '#' must be one of
    * its tags exactly ("#pd": point defense only, not a name with "pd" in it). The TAGS chips add and take away such
    * words.
    */
   private boolean matches(RefitScreen.Option var1, RefitScreen.Row var2, FriendRefit.Names var3) {
      boolean mod = var2.kind == 5;
      String var4 = (var1.name != null ? var1.name : (mod ? var3.mod(var1.key) : var3.item(var1.key))) + " " + var1.key;
      var4 = var4.toLowerCase() + " " + design(var1.key, mod) + " " + tagText(var1.key, mod);

      for (String var8 : this.search.toLowerCase().trim().split("\\s+")) {
         if (var8.startsWith("#")) {
            if (var8.length() > 1 && !RefitFilter.hasTag(var1.key, mod, var8.substring(1))) return false;
         } else if (!var4.contains(var8)) {
            return false;
         }
      }

      return true;
   }

   /** An item's tags as one string for the plain search ("pd kinetic strike ..."). */
   private static String tagText(String key, boolean hullMod) {
      StringBuilder sb = new StringBuilder();
      for (String t : RefitFilter.tagsOf(key, hullMod)) sb.append(t).append(' ');
      return sb.toString();
   }

   /** The '#' tags in the search, as chosen by the TAGS chips or typed. */
   private java.util.Set<String> chosenTags() {
      java.util.Set<String> out = new java.util.LinkedHashSet<String>();
      for (String w : this.search.toLowerCase().trim().split("\\s+")) if (w.length() > 1 && w.startsWith("#")) out.add(RefitFilter.norm(w.substring(1)));
      return out;
   }

   /** A TAGS chip clicked: its '#' word added to the search, or taken out if it is there. */
   private void toggleTag(String tag) {
      String word = "#" + tag;
      StringBuilder sb = new StringBuilder();
      boolean had = false;
      for (String w : this.search.trim().split("\\s+")) {
         if (w.isEmpty()) continue;
         if (w.equalsIgnoreCase(word)) { had = true; continue; }
         sb.append(sb.length() > 0 ? " " : "").append(w);
      }
      if (!had) sb.append(sb.length() > 0 ? " " : "").append(word);
      this.search = sb.length() > SEARCH_MAX ? this.search : sb.toString();
   }

   /** Longest search (typed or built by the TAGS chips). */
   private static final int SEARCH_MAX = 80;

   private void addFrom(List<RefitScreen.Option> var1, List<RefitData.Item> var2, String var3, RefitData.Market var4, RefitScreen.Row var5, WeaponSlotAPI var6) {
      Iterator var7 = var2.iterator();

      while (true) {
         RefitData.Item var8;
         while (true) {
            if (!var7.hasNext()) {
               return;
            }

            var8 = (RefitData.Item)var7.next();
            if (var8.kind == 1 == (var5.kind == 1) && var8.count > 0) {
               if (var6 == null) {
                  break;
               }

               try {
                  WeaponSpecAPI var9 = Global.getSettings().getWeaponSpec(var8.id);
                  if (!var6.weaponFits(var9)) {
                     continue;
                  }
                  break;
               } catch (Throwable var10) {
               }
            }
         }

         boolean var11 = var4 == null || var4.usable && !var4.cantBuy.contains(var8.key());
         var1.add(new RefitScreen.Option(var8.key(), var3, var8.count, var4 == null ? 0.0F : this.data.buyPrice(var4, var8.key()), var11));
      }
   }

   private List<String> sources(RefitScreen.Row var1, FriendRefit.Names var2) {
      LinkedHashSet var3 = new LinkedHashSet();

      for (RefitScreen.Option var5 : this.options(var1, var2, false)) {
         if (var5.key != null && !var5.from.isEmpty()) {
            var3.add(var5.from);
         }
      }

      return new ArrayList<>(var3);
   }

   private RefitRequest.Change changeFor(RefitScreen.Row var1) {
      boolean var2 = var1.kind == 1;
      RefitRequest.Change var3 = this.req.change(var1.id, var2);
      if (var3 == null) {
         var3 = new RefitRequest.Change();
         var3.wing = var2;
         var3.place = var1.id;
         String var4 = var2 ? this.data.wings.get(Integer.parseInt(var1.id)) : this.data.weaponIn(var1.id);
         var3.item = var4 == null ? "" : var4;
         var3.from = "";
         this.req.changes.add(var3);
      }

      return var3;
   }

   private void pick(RefitScreen.Row var1, RefitScreen.Option var2) {
      if (var1.kind == 5 && var2.elsewhere) {
         this.status = var2.name + " is unavailable: the host doesn't know that hull mod.";
         this.statusColor = Panel.WARN;
      } else if (var1.kind == 5) {
         if (var2.key != null && !this.req.addMods.contains(var2.key)) {
            this.req.addMods.add(var2.key);
         }
      } else if (var2.key == null || !var2.elsewhere && var2.usable) {
         RefitRequest.Change var5 = this.changeFor(var1);
         var5.item = var2.key == null ? "" : var2.key.substring(2);
         var5.from = var2.key == null ? "" : var2.from;
         this.tidy();
      } else {
         RefitRequest.Change var3 = this.changeFor(var1);
         var3.item = var2.key.substring(2);
         var3.from = "any";
         this.tidy();
         String var4 = var2.name != null ? var2.name : new FriendRefit.Names(this.data).item(var2.key);
         this.status = var4.replace(" LPC", "") + " isn't to be had here. Save this refit for later, or click WISH on its card to put it on your wish list.";
         this.statusColor = Style.ACCENT;
      }
   }

   private void tidy() {
      RefitPlan var1 = this.plan();

      for (int var2 = this.req.changes.size() - 1; var2 >= 0; var2--) {
         if (var1.sameAsBefore(this.req.changes.get(var2))) {
            this.req.changes.remove(var2);
         }
      }
   }

   private void undo(RefitScreen.Row var1) {
      if (var1 != null) {
         if (var1.kind == 0 || var1.kind == 1) {
            RefitRequest.Change var2 = this.req.change(var1.id, var1.kind == 1);
            if (var2 != null) {
               this.req.changes.remove(var2);
            }
         } else if (var1.kind == 2) {
            this.req.vents = this.data.vents;
         } else if (var1.kind == 3) {
            this.req.caps = this.data.caps;
         } else if (var1.kind == 4) {
            this.req.removeMods.remove(var1.id);
            this.req.addMods.remove(var1.id);
            this.req.buildIn.remove(var1.id);
         } else if (var1.kind == 6) {
            this.req.note = "";
         } else if (var1.kind == GROUPS) {
            this.req.groups = null;
         } else if (var1.kind == LOADOUT && this.loadout(var1) != null) {
            this.pickLoadout(this.loadout(var1), this.loadout(var1).current);
         }
      }
   }

   private boolean changed(RefitScreen.Row var1) {
      if (var1 == null) {
         return false;
      } else if (var1.kind == 0 || var1.kind == 1) {
         return this.req.change(var1.id, var1.kind == 1) != null;
      } else if (var1.kind == 2) {
         return this.req.vents != this.data.vents;
      } else if (var1.kind == 3) {
         return this.req.caps != this.data.caps;
      } else if (var1.kind == 4) {
         return this.req.removeMods.contains(var1.id) || this.req.addMods.contains(var1.id) || this.req.buildIn.contains(var1.id);
      } else if (var1.kind == LOADOUT) {
         RefitData.Loadout var2 = this.loadout(var1);
         return var2 != null && this.picked(var2) != var2.current;
      } else if (var1.kind == GROUPS) {
         return this.req.groups != null && this.data.groups != null && !RefitData.sameGroups(this.req.groups, this.data.groups);
      } else {
         return var1.kind == 6 ? !this.req.note.isEmpty() || this.renaming() || this.officerChanged() : false;
      }
   }

   private void cycleDestination(RefitScreen.Row var1) {
      if (var1 != null && (var1.kind == 0 || var1.kind == 1)) {
         RefitRequest.Change var2 = this.req.change(var1.id, var1.kind == 1);
         String var3 = var2 == null ? null : this.plan().before(var2);
         if (var2 != null && var3 != null) {
            ArrayList var4 = new ArrayList();
            var4.add("cargo");
            if (this.data.hasStorage) {
               var4.add("storage");
            }

            for (RefitData.Market var6 : this.data.markets) {
               if (var6.usable && !var6.cantSell.contains(var3)) {
                  var4.add(var6.id);
               }
            }

            int var7 = var4.indexOf(var2.to);
            var2.to = (String)var4.get((var7 + 1) % var4.size());
         }
      }
   }

   private void toggleBuildIn(RefitScreen.Row var1) {
      if (var1 != null && var1.kind == 4 && !this.data.sMods.contains(var1.id) && !this.data.permaMods.contains(var1.id) && !this.hullBuiltIn(var1.id)) {
         if (!this.req.buildIn.remove(var1.id)) {
            if (!this.req.removeMods.contains(var1.id)) {
               this.req.buildIn.add(var1.id);
            }
         }
      }
   }

   private void toggleRemove(RefitScreen.Row var1) {
      if (var1 != null && var1.kind == 4) {
         if (this.req.addMods.remove(var1.id)) {
            this.req.buildIn.remove(var1.id);
         } else if (this.data.hullmods.contains(var1.id)) {
            if (!this.req.removeMods.remove(var1.id)) {
               this.req.removeMods.add(var1.id);
               this.req.buildIn.remove(var1.id);
            }
         }
      }
   }

   private void adjust(RefitScreen.Row var1, int var2) {
      if (var1 != null) {
         if (var1.kind == 2) {
            this.req.vents = Math.max(0, Math.min(this.data.maxVents > 0 ? this.data.maxVents : 999, this.req.vents + var2));
         }

         if (var1.kind == 3) {
            this.req.caps = Math.max(0, Math.min(this.data.maxCaps > 0 ? this.data.maxCaps : 999, this.req.caps + var2));
         }
      }
   }

   private boolean docked() {
      return this.data != null && !this.data.market.isEmpty();
   }

   private int trySend() {
      RefitPlan var1 = this.plan();
      this.saveDraft();
      if (var1.isEmpty() && (this.renaming() || this.officerChanged())) {
         this.typingName = false;
         this.typingOfficer = 0;
         return 2; // a new name alone: the host takes it anywhere, no market needed
      } else if (var1.isEmpty()) {
         this.status = "Nothing is changed yet.";
         this.statusColor = Panel.WARN;
         return 0;
      } else if (!this.docked()) {
         this.status = "The host isn't docked at a market. Your plan is kept: send it when they are, or SAVE it.";
         this.statusColor = Panel.WARN;
         return 0;
      } else if (!var1.allProblems().isEmpty()) {
         this.status = "Fix what is in red first.";
         this.statusColor = Panel.BAD;
         return 0;
      } else {
         return 2;
      }
   }

   int key(int var1, char var2, boolean var3, boolean var4) {
      if (this.data == null || this.req == null) {
         return var1 == 1 ? 1 : 0;
      } else if (this.typingSearch) {
         if (var1 == 1) {
            if (this.search.isEmpty()) {
               this.typingSearch = false;
            } else {
               this.search = "";
            }
         } else if (var1 == 28 || var1 == 156 || var1 == 15) {
            this.typingSearch = false;
         } else if (var1 == 14) {
            if (!this.search.isEmpty()) {
               this.search = this.search.substring(0, this.search.length() - 1);
            }
         } else if (var2 >= ' ' && var2 < 127 && this.search.length() < SEARCH_MAX) {
            this.search = this.search + var2;
         }

         this.optAt = 0;
         this.cardScroll = 0;
         return 0;
      } else if (var3 && var1 == 33) {
         this.typingSearch = true;
         this.typingNote = false;
         return 0;
      } else if (this.typingOfficer != 0) {
         String cur = this.typingOfficer == 1 ? this.req.officerFirst : this.req.officerLast;
         if (var1 == 1 || var1 == 28 || var1 == 156) {
            this.typingOfficer = 0;
            this.req.officerFirst = RefitRequest.cleanName(this.req.officerFirst);
            this.req.officerLast = RefitRequest.cleanName(this.req.officerLast);
            return 0;
         } else if (var1 == 15) { // Tab: first <-> last
            this.typingOfficer = 3 - this.typingOfficer;
            return 0;
         } else if (var1 == 14) {
            if (!cur.isEmpty()) cur = cur.substring(0, cur.length() - 1);
         } else if (var2 >= ' ' && var2 != 127 && cur.length() < RefitRequest.MAX_NAME) {
            cur = cur + var2;
         }
         if (this.typingOfficer == 1) this.req.officerFirst = cur; else this.req.officerLast = cur;
         return 0;
      } else if (this.typingName) {
         if (var1 == 1 || var1 == 28 || var1 == 156) {
            this.typingName = false;
            this.req.shipName = RefitRequest.cleanName(this.req.shipName);
         } else if (var1 == 14) {
            if (!this.req.shipName.isEmpty()) {
               this.req.shipName = this.req.shipName.substring(0, this.req.shipName.length() - 1);
            }
         } else if (var2 >= ' ' && var2 != 127 && this.req.shipName.length() < RefitRequest.MAX_NAME) {
            this.req.shipName = this.req.shipName + var2;
         }

         return 0;
      } else if (this.typingNote) {
         if (var1 == 1 || var1 == 28 || var1 == 156) {
            this.typingNote = false;
         } else if (var1 == 14) {
            if (!this.req.note.isEmpty()) {
               this.req.note = this.req.note.substring(0, this.req.note.length() - 1);
            }
         } else if (var2 >= ' ' && var2 < 127 && this.req.note.length() < 160) {
            this.req.note = this.req.note + var2;
         }

         return 0;
      } else {
         List var5 = this.rows();
         RefitScreen.Row var6 = this.marked(var5);
         if (var3 && Panel.isEnter(var1)) {
            return this.trySend();
         } else if (var1 == 34 && !var3) {
            return GAME_REFIT;
         } else if (var1 == 1) {
            return 1;
         } else if (var1 == 44) {
            if (var4) {
               this.reset(this.data);
            } else {
               this.undo(var6);
            }

            return 0;
         } else if (var1 == 31) {
            this.cycleDestination(var6);
            return 0;
         } else if (var1 == 48) {
            this.toggleBuildIn(var6);
            return 0;
         } else if (var1 == 211) {
            this.toggleRemove(var6);
            return 0;
         } else if (var1 != 200 && var1 != 208) {
            if (var6 != null && (var6.kind == 2 || var6.kind == 3)) {
               if (var1 == 203 || var1 == 205) {
                  this.adjust(var6, (var1 == 205 ? 1 : -1) * (var4 ? 5 : 1));
               }

               return 0;
            } else if (var6 != null && var6.kind == LOADOUT) {
               RefitData.Loadout var9 = this.loadout(var6);
               if (var9 != null && (var1 == 203 || var1 == 205)) {
                  int var10 = var9.mods.size();
                  this.pickLoadout(var9, (this.picked(var9) + (var1 == 205 ? 1 : var10 - 1)) % var10);
               }

               return 0;
            } else {
               List var8 = this.options(var6, new FriendRefit.Names(this.data), true);
               if (var8.isEmpty()) {
                  return 0;
               } else {
                  if (var1 == 203) {
                     this.optAt = (this.optAt + var8.size() - 1) % var8.size();
                  } else if (var1 == 205) {
                     this.optAt = (this.optAt + 1) % var8.size();
                  } else if (Panel.isEnter(var1)) {
                     this.pick(var6, (RefitScreen.Option)var8.get(Math.max(0, Math.min(var8.size() - 1, this.optAt))));
                  }

                  return 0;
               }
            }
         } else {
            int var7 = this.rowAt;

            do {
               var7 = (var7 + (var1 == 200 ? var5.size() - 1 : 1)) % var5.size();
            } while ((((RefitScreen.Row)var5.get(var7)).kind == 7 || this.hidden(var5, var7)) && var7 != this.rowAt);

            this.mark(var5, var7);
            return 0;
         }
      }
   }

   int click(float var1, float var2) {
      if (this.data != null && this.req != null) {
         List var3 = this.rows();
         // A click anywhere but the box being typed in finishes typing there (no Enter needed); the click goes on.
         if (this.typingName || this.typingOfficer != 0 || this.typingNote) {
            boolean onBox = false;
            for (RefitScreen.Hit h : this.hits) {
               if (!h.has(var1, var2) || h.type != 4) continue;
               if (this.typingName && h.index == B_NAME || this.typingOfficer != 0 && (h.index == B_FIRST || h.index == B_LAST) || this.typingNote && h.index == 11) onBox = true;
            }
            if (!onBox) {
               this.typingName = false;
               this.typingNote = false;
               this.typingOfficer = 0;
               this.req.shipName = RefitRequest.cleanName(this.req.shipName);
               this.req.officerFirst = RefitRequest.cleanName(this.req.officerFirst);
               this.req.officerLast = RefitRequest.cleanName(this.req.officerLast);
            }
         }

         for (int var4 = this.hits.size() - 1; var4 >= 0; var4--) {
            RefitScreen.Hit var5 = this.hits.get(var4);
            if (var5.has(var1, var2)) {
               sound();
               RefitScreen.Row var6 = this.marked(var3);
               switch (var5.type) {
                  case 0:
                     this.mark(var3, var5.index);
                     return 0;
                  case 1:
                     List var14 = this.options(var6, new FriendRefit.Names(this.data), true);
                     if (var5.index >= 0 && var5.index < var14.size()) {
                        this.optAt = var5.index;
                        this.pick(var6, (RefitScreen.Option)var14.get(var5.index));
                     }

                     return 0;
                  case 2:
                     this.tab = var5.id;
                     this.optAt = 0;
                     this.cardScroll = 0;
                     return 0;
                  case 3:
                     for (int var13 = 0; var13 < var3.size(); var13++) {
                        if (((RefitScreen.Row)var3.get(var13)).kind == 0 && ((RefitScreen.Row)var3.get(var13)).id.equals(var5.id)) {
                           this.mark(var3, var13);
                           this.keepVisible(var13);
                        }
                     }

                     return 0;
                  case 4:
                  default:
                     switch (var5.index) {
                        case 0:
                           return this.trySend();
                        case 1:
                           this.reset(this.data);
                           return 0;
                        case 2:
                           return 1;
                        case 3:
                           this.cycleDestination(var6);
                           return 0;
                        case 4:
                           this.undo(var6);
                           return 0;
                        case 5:
                           this.adjust(var6, -5);
                           return 0;
                        case 6:
                           this.adjust(var6, -1);
                           return 0;
                        case 7:
                           this.adjust(var6, 1);
                           return 0;
                        case 8:
                           this.adjust(var6, 5);
                           return 0;
                        case 9:
                           this.toggleRemove(var6);
                           return 0;
                        case 10:
                           this.toggleBuildIn(var6);
                           return 0;
                        case 11:
                           this.typingNote = true;
                           this.typingName = false;
                           this.typingOfficer = 0;
                           this.typingSearch = false;
                           return 0;
                        case B_NAME:
                           if (this.req.shipName.isEmpty()) this.req.shipName = this.data.shipName;
                           this.typingOfficer = 0;
                           this.typingName = true;
                           this.typingNote = false;
                           this.typingSearch = false;
                           return 0;
                        case B_FIRST:
                        case B_LAST:
                           if (this.req.officerFirst.isEmpty()) this.req.officerFirst = this.data.officerFirst;
                           if (this.req.officerLast.isEmpty()) this.req.officerLast = this.data.officerLast;
                           this.typingOfficer = var5.index == B_FIRST ? 1 : 2;
                           this.typingName = false;
                           this.typingNote = false;
                           this.typingSearch = false;
                           return 0;
                        case B_PORTRAIT:
                           this.req.officerPortrait = var5.id.equals(this.data.officerPortrait) ? "" : var5.id;
                           return 0;
                        case B_PORT_PREV:
                           this.portraitPage--;
                           return 0;
                        case B_PORT_NEXT:
                           this.portraitPage++;
                           return 0;
                        case B_OFFICER_BACK:
                           this.req.officerFirst = "";
                           this.req.officerLast = "";
                           this.req.officerPortrait = "";
                           this.typingOfficer = 0;
                           return 0;
                        case B_ZOOM_OUT:
                           this.zoomBy(1f / 1.25f);
                           return 0;
                        case B_ZOOM_IN:
                           this.zoomBy(1.25f);
                           return 0;
                        case B_ZOOM_FIT:
                           this.zoom = 1f;
                           return 0;
                        case B_NAME_BACK:
                           this.req.shipName = "";
                           this.typingName = false;
                           return 0;
                        case 12:
                           this.req.note = "";
                           return 0;
                        case 13:
                           this.typingSearch = true;
                           this.typingNote = false;
                           return 0;
                        case 14:
                           this.search = "";
                           this.typingSearch = false;
                           this.optAt = 0;
                           this.cardScroll = 0;
                           return 0;
                        case 15:
                           this.shownMax += 20;
                           return 0;
                        case 16:
                           this.availableOnly = !this.availableOnly;
                           this.cardScroll = 0;
                           this.optAt = 0;
                           return 0;
                        case 17:
                           this.savedView = !this.savedView;
                           return 0;
                        case 18:
                           int var12 = SavedRefits.freeSlot(this.data.memberId);
                           if (var12 == 0) {
                              this.savedView = true;
                              this.status = "All 3 saved refits of this ship are taken: pick one to save over.";
                              this.statusColor = Panel.WARN;
                              return 0;
                           }

                           this.saveTo(var12);
                           return 0;
                        case 19:
                           this.wishFor(this.plan());
                           return 0;
                        case 20:
                           this.savedView = false;
                           return 0;
                        case B_ARRANGE:
                           this.autoArrange();
                           return 0;
                        case B_GROUPS_NOW:
                           return this.req != null && this.req.groups != null && this.changed(new RefitScreen.Row(GROUPS, "")) ? GROUPS_NOW : 0;
                        default:
                           if (var5.index >= LOADOUT_PICK) {
                              RefitData.Loadout var15 = this.loadout(var6);
                              if (var15 != null && var5.index - LOADOUT_PICK < var15.mods.size()) {
                                 this.pickLoadout(var15, var5.index - LOADOUT_PICK);
                              }
                           } else if (var5.index >= 100) {
                              int var11 = (var5.index - 100) / 10;
                              int var8 = (var5.index - 100) % 10;
                              SavedRefits.Saved var9 = SavedRefits.get(this.data.memberId, var11);
                              if (var8 == 0) {
                                 this.saveTo(var11);
                              } else if (var8 == 1) {
                                 this.load(var11);
                              } else if (var8 == 2) {
                                 SavedRefits.delete(this.data.memberId, var11);
                                 this.status = "Saved refit " + var11 + " deleted.";
                                 this.statusColor = Panel.DIM;
                              } else if (var8 == 3 && var9 != null) {
                                 RefitRequest var10 = this.forHere(var9.request);
                                 if (var10 != null) {
                                    this.wishFor(this.plan(var10));
                                 }
                              }
                           }

                           return 0;
                     }
                  case 5:
                     LinkedHashMap var7 = new LinkedHashMap();
                     var7.put(var5.id, 1);
                     WishView.add(var7);
                     this.status = new FriendRefit.Names(this.data).item(var5.id).replace(" LPC", "") + " added to your wish list.";
                     this.statusColor = Panel.GOOD;
                     return 0;
                  case 6:
                     WishView.remove(var5.id);
                     this.status = new FriendRefit.Names(this.data).item(var5.id).replace(" LPC", "") + " taken off your wish list.";
                     this.statusColor = Panel.DIM;
                     return 0;
                  case 7:
                     if (!this.folded.remove(var5.id)) {
                        this.folded.add(var5.id);
                     }

                     return 0;
                  case H_GCELL:
                     this.moveToGroup(var5.id, var5.index);
                     return 0;
                  case H_FILTER:
                     this.filterClick(var6, var5.index, var1);
                     return 0;
                  case H_GMODE: {
                     List<RefitData.Group> g = this.editGroups();
                     if (g != null) { g.get(var5.index).alternating = !g.get(var5.index).alternating; this.tidyGroups(); }
                     return 0;
                  }
                  case H_GAUTO: {
                     List<RefitData.Group> g = this.editGroups();
                     if (g != null) { g.get(var5.index).autofire = !g.get(var5.index).autofire; this.tidyGroups(); }
                     return 0;
                  }
               }
            }
         }

         this.typingNote = false;
         this.typingSearch = false;
         return 0;
      } else {
         return 0;
      }
   }

   boolean scroll(float var1, float var2, int var3) {
      int var4 = var3 > 0 ? -1 : 1;
      if (this.portraitArea != null && var1 >= this.portraitArea[0] && var1 <= this.portraitArea[0] + this.portraitArea[2] && var2 >= this.portraitArea[1] && var2 <= this.portraitArea[1] + this.portraitArea[3]) {
         this.portraitPage += var3 > 0 ? -1 : 1; // the wheel over the portraits: the page before or after
         return true;
      } else if (this.pictureArea != null && var1 >= this.pictureArea[0] && var1 <= this.pictureArea[0] + this.pictureArea[2] && var2 >= this.pictureArea[1] && var2 <= this.pictureArea[1] + this.pictureArea[3]) {
         this.zoomBy(var3 > 0 ? 1.25f : 1f / 1.25f); // the wheel over the ship: zoom
         return true;
      } else if (this.groupArea != null && var1 >= this.groupArea[0] && var1 <= this.groupArea[0] + this.groupArea[2] && var2 >= this.groupArea[1] && var2 <= this.groupArea[1] + this.groupArea[3]) {
         this.groupScroll = Math.max(0, this.groupScroll + var4);
         return true;
      } else if (this.tileArea != null
         && var1 >= this.tileArea[0]
         && var1 <= this.tileArea[0] + this.tileArea[2]
         && var2 >= this.tileArea[1]
         && var2 <= this.tileArea[1] + this.tileArea[3]) {
         this.rowScroll = Math.max(0, this.rowScroll + var4);
         return true;
      } else if (this.cardArea != null
         && var1 >= this.cardArea[0]
         && var1 <= this.cardArea[0] + this.cardArea[2]
         && var2 >= this.cardArea[1]
         && var2 <= this.cardArea[1] + this.cardArea[3]) {
         if (var4 > 0 && this.cardScroll >= this.maxCardScroll && this.moreLeft > 0) {
            this.shownMax += 20;
         }

         this.cardScroll = Math.max(0, this.cardScroll + var4);
         return true;
      } else {
         return false;
      }
   }

   private String groupSummary(List<RefitScreen.Row> var1, int var2, RefitPlan var3) {
      int var4 = 0;
      int var5 = 0;
      int var6 = 0;

      for (int var7 = var2 + 1; var7 < var1.size() && ((RefitScreen.Row)var1.get(var7)).kind != 7; var7++) {
         RefitScreen.Row var8 = (RefitScreen.Row)var1.get(var7);
         if (var8.kind != 5) {
            var4++;
            if (this.changed(var8)) {
               var5++;
            }

            if ((var8.kind == 0 || var8.kind == 1) && var3.unavailable.contains((var8.kind == 1 ? "f" : "w") + var8.id)) {
               var6++;
            }
         }
      }

      return "(" + var4 + (var5 > 0 ? ",  " + var5 + " CHANGED" : "") + (var6 > 0 ? ",  " + var6 + " NOT HERE" : "") + ")";
   }

   private void keepVisible(int var1) {
      if (var1 < this.rowScroll) {
         this.rowScroll = var1;
      }

      if (var1 >= this.rowScroll + this.tilesShown) {
         this.rowScroll = var1 - this.tilesShown + 1;
      }
   }

   private static void sound() {
      try {
         Global.getSoundPlayer().playUISound("ui_button_pressed", 1.0F, 1.0F);
      } catch (Throwable var1) {
      }
   }

   void render(LobbyScreen.View var1, float var2, float var3, float var4, float var5) {
      String var6 = this.ui.body;
      this.hits.clear();
      this.portraitArea = null; // (set again if drawn this frame)
      this.pictureArea = null;
      this.tileArea = null;
      this.cardArea = null;
      this.groupArea = null;
      Roster.Member var7 = var1.roster == null ? null : var1.roster.pickOf(var1.me);
      this.setData(var1.refitData);
      String var8 = "REFIT" + (var7 == null ? "" : ":  " + Roster.label(var7).toUpperCase());
      String var9 = this.data == null
         ? ""
         : (this.data.market.isEmpty() ? "host not at a market" : "docked at " + this.data.market)
            + "     host has "
            + grouped((long)Math.round(this.data.credits))
            + " credits, "
            + this.data.storyPoints
            + " story point"
            + (this.data.storyPoints == 1 ? "" : "s");
      float var10 = Style.window(var2, var3 - var5, var4, var5, var8, var9) - 14.0F;
      if (this.data != null && this.req != null && var7 != null && this.data.memberId.equals(var7.id)) {
         FriendRefit.Names var11 = new FriendRefit.Names(this.data);
         this.estimateCosts(this.req);
         RefitPlan var12 = new RefitPlan(this.data, this.req, var11);
         long var13 = System.currentTimeMillis();
         if (var13 - this.savedAt > 3000L) {
            this.savedAt = var13;
            this.saveDraft();
         }

         List var15 = this.rows();
         RefitScreen.Row var16 = this.marked(var15);
         float var17 = 56.0F;
         float var18 = var3 - var5 + var17 + 14.0F;
         float var19 = 28.0F;
         float var20 = var4 - 40.0F - 2.0F * var19;
         float var21 = var20 * 0.31F;
         float var22 = var20 * 0.31F;
         float var23 = var20 - var21 - var22;
         float var24 = var2 + 20.0F;
         float var25 = var24 + var21 + var19;
         float var26 = var25 + var22 + var19;
         LobbyScreen.fill(var25 - var19 / 2.0F, var18, 1.0F, var10 - var18, Style.RULE);
         LobbyScreen.fill(var26 - var19 / 2.0F, var18, 1.0F, var10 - var18, Style.RULE);
         if (!this.docked()) {
            var10 = Style.callout(
                  "The host isn't docked at a market. Plan your refit with what the host carries; it is kept, and you can send it once the host docks. Items from a market are checked again there.",
                  Panel.WARN,
                  var24,
                  var10,
                  var4 - 40.0F
               )
               - 12.0F;
         }

         if (this.shipFor != var7) { this.shipFor = var7; this.statsKey = ""; } // (its officer's skills count in the pop-ups)
         this.workStats();
         Tips.ship(this.effectsShip);
         this.ship(var12, var7, var16, var15, var24, var10, var21, var18);
         this.tiles(var15, var12, var11, var25, Style.section("Loadout", var25, var10, var22) - 4.0F, var22, var18);
         if (this.savedView) {
            this.savedRefits(var26, var10, var23, var18);
         } else {
            this.side(var16, var12, var11, var26, var10, var23, var18);
         }

         LobbyScreen.fill(var2 + 1.0F, var3 - var5 + var17, var4 - 2.0F, 1.0F, Style.RULE);
         this.bottomBar(var12, var2 + 20.0F, var3 - var5 + 12.0F, var4 - 40.0F, var17 - 22.0F);
      } else {
         this.ui.text("Asking the host for your ship and what this market has...", var6, Panel.DIM, var2 + 16.0F, var10, var4 - 32.0F);
         this.button(var2 + var4 - 16.0F - 120.0F, var3 - var5 + 12.0F, 120.0F, 34.0F, "BACK", Panel.DIM, true, 2);
      }
   }

   private float button(float var1, float var2, float var3, float var4, String var5, Color var6, boolean var7, int var8) {
      boolean var9 = var7 && LobbyScreen.inside(var1, var2, var3, var4);
      Style.button(var1, var2, var3, var4, var5, var6, var7, var9);
      if (var7) {
         this.hits.add(new RefitScreen.Hit(var1, var2, var3, var4, 4, var8, ""));
      }

      return var1 + var3;
   }

   static SpriteAPI picture(String var0, boolean var1) {
      if (var0 == null) {
         return null;
      } else {
         try {
            if (var1) {
               return LobbyScreen.sprite(Global.getSettings().getHullModSpec(var0).getSpriteName());
            } else {
               String var2 = var0.substring(2);
               if (var0.startsWith("f:")) {
                  return LobbyScreen.sprite(Global.getSettings().getFighterWingSpec(var2).getVariant().getHullSpec().getSpriteName());
               } else {
                  WeaponSpecAPI var3 = Global.getSettings().getWeaponSpec(var2);
                  SpriteAPI var4 = LobbyScreen.sprite(var3.getTurretSpriteName());
                  return var4 != null ? var4 : LobbyScreen.sprite(var3.getHardpointSpriteName());
               }
            }
         } catch (Throwable var5) {
            return null;
         }
      }
   }

   static void iconBox(SpriteAPI var0, float var1, float var2, float var3, boolean var4) {
      LobbyScreen.fill(var1, var2, var3, var3, ICON_BACK);
      if (var0 != null) {
         LobbyScreen.icon(var0, var1 + 2.0F, var2 + 2.0F, var3 - 4.0F, var4 ? 0.4F : 1.0F);
      }
   }

   /**
    * An item's picture in its box: a weapon ("w:" key) whole, base and barrel (ShipPicture.weaponIcon); a wing's
    * craft or a hull mod's icon (hullMod: the key is the hull mod's id) as picture() gives it. Faded: at 40%.
    */
   static void itemBox(String key, boolean hullMod, float x, float y, float size, boolean faded) {
      if (key != null && !hullMod && key.startsWith("w:")) {
         LobbyScreen.fill(x, y, size, size, ICON_BACK);
         try {
            if (ShipPicture.weaponIcon(key.substring(2), x + 2.0F, y + 2.0F, size - 4.0F, faded ? 0.4F : 1.0F)) return;
         } catch (Throwable t) { /* the plain picture then */ }
      }
      iconBox(picture(key, hullMod), x, y, size, faded);
   }

   private void ship(RefitPlan var1, Roster.Member var2, RefitScreen.Row var3, List<RefitScreen.Row> var4, float var5, float var6, float var7, float var8) {
      String var9 = this.ui.body;
      // A short screen (1280 x 720): the stats start folded, once, so limits, cost and what to fix fit (a click opens them).
      this.compact = var6 - var8 < 620.0F;
      if (this.compact && !this.compactFolded) {
         this.compactFolded = true;
         this.folded.add("l:stats");
      }
      var6 = this.foldHead("l:ship", "Ship", this.data.hullId, var5, var6, var7) - 4.0F;
      float var10 = var6;
      if (!this.isFolded("l:ship")) {
         var10 = this.shipPicture(var2, var3, var5, var6, var7, var8);
      }

      var10 = this.stats(var5, var10, var7) - 8.0F;

      var10 = this.foldHead(
            "l:limits", "Limits", "OP " + var1.opUsed + " / " + this.data.opMax + (var1.opUsed > this.data.opMax ? "  OVER" : ""), var5, var10, var7
         )
         - 2.0F;
      if (!this.isFolded("l:limits") && var10 - 90.0F >= var8) {
         var10 = this.limit("Ordnance points", var1.opUsed, this.data.opMax, var5, var10, var7) - 4.0F;
         var10 = this.limit("Flux vents", this.req.vents, this.data.maxVents, var5, var10, var7) - 4.0F;
         var10 = this.limit("Flux capacitors", this.req.caps, this.data.maxCaps, var5, var10, var7) - 4.0F;
         var10 = this.limit("S-mods", var1.sMods, this.data.maxSMods, var5, var10, var7) - 12.0F;
      } else {
         var10 -= 6.0F;
      }

      int var11 = var1.net();
      String var12 = var1.buy == 0 && var1.sell == 0
         ? "none"
         : (var1.buy > 0 ? "pay " + grouped((long)var1.buy) : "")
            + (var1.buy > 0 && var1.sell > 0 ? ",  " : "")
            + (var1.sell > 0 ? "receive " + grouped((long)var1.sell) : "");
      if (var10 - 20.0F < var8) {
         return; // (no room for more: fold a section above to see the rest)
      }
      var10 = this.foldHead("l:cost", "Cost", var12 + (var1.storyPoints > 0 ? ",  " + var1.storyPoints + " SP" : ""), var5, var10, var7) - 2.0F;
      if (!this.isFolded("l:cost") && var10 - 50.0F >= var8) {
         var10 = this.pair(
               "Credits",
               var12,
               "host has " + grouped((long)Math.round(this.data.credits)),
               (float)var11 > this.data.credits ? Panel.BAD : Panel.TEXT,
               var5,
               var10,
               var7
            )
            - 4.0F;
         Style.meter(var5, var10 - 3.0F, var7, 3.0F, (float)Math.max(0, var11), Math.max(1.0F, this.data.credits));
         var10 -= 8.0F;
         var10 = this.pair(
               "Story points",
               String.valueOf(var1.storyPoints),
               "host has " + this.data.storyPoints,
               var1.storyPoints > this.data.storyPoints ? Panel.BAD : Panel.TEXT,
               var5,
               var10,
               var7
            )
            - 12.0F;
      } else {
         var10 -= 6.0F;
      }

      List<String> var13 = new ArrayList<String>(var1.unavailable);
      if (!var13.isEmpty()) {
         var10 = this.foldHead(
               "l:nothere", this.docked() ? "Not available at " + this.data.market : "Waits for a market", String.valueOf(var13.size()), var5, var10, var7
            )
            - 2.0F;
         if (!this.isFolded("l:nothere")) {
            for (String var15 : var13) {
               if (var10 - 40.0F < var8) {
                  break;
               }

               boolean var16 = var15.startsWith("f");
               String var17 = var15.substring(1);
               RefitRequest.Change var18 = this.req.change(var17, var16);
               String var19 = var18 == null
                  ? var17
                  : (
                     var18.item.isEmpty()
                        ? "Removed: " + this.names(var1, var18)
                        : new FriendRefit.Names(this.data).item(RefitData.key(var16 ? 1 : 0, var18.item)).replace(" LPC", "")
                  );
               String var20 = (var16 ? "Bay " + (Integer.parseInt(var17) + 1) : slotKind(this.slotOf(var17)))
                  + ":  "
                  + var19
                  + (this.docked() ? "   (pick another)" : "");
               float var21 = var10;
               var10 = Style.callout(var20, this.docked() ? Panel.WARN : Style.ACCENT, var5, var10, var7) - 3.0F;
               int var22 = rowIndex(var4, var16 ? 1 : 0, var17);
               if (var22 >= 0) {
                  this.hits.add(new RefitScreen.Hit(var5, var10 + 3.0F, var7, var21 - var10 - 3.0F, 0, var22, ""));
               }
            }
         }

         if (!var1.wanted.isEmpty() && var10 - 40.0F >= var8) {
            var10 -= 4.0F;
            this.button(var5, var10 - 28.0F, Math.min(var7, 280.0F), 28.0F, "ADD MISSING TO WISH LIST (" + var1.wantedCount() + ")", Panel.GOOD, true, 19);
            var10 -= 34.0F;
         }

         var10 -= 8.0F;
      }

      var10 = this.wishListView(var5, var10, var7, var8);
      List var38 = var1.allProblems();
      var38.removeAll(var1.unavailableWhy);
      if (!var38.isEmpty() && var10 - 20.0F >= var8) {
         var10 = this.foldHead("l:fix", "To fix before sending", String.valueOf(var38.size()), var5, var10, var7) - 2.0F;
         if (!this.isFolded("l:fix")) {
            for (int var39 = 0; var39 < var38.size(); var39++) {
               if (var10 - 40.0F < var8) {
                  var10 = this.ui.text("and " + (var38.size() - var39) + " more", var9, Panel.BAD, var5, var10, var7) - 1.0F;
                  break;
               }

               var10 = Style.callout((String)var38.get(var39), Panel.BAD, var5, var10, var7) - 3.0F;
            }
         }
      }
   }

   private float shipPicture(Roster.Member var1, RefitScreen.Row var2, float var3, float var4, float var5, float var6) {
      String var7 = this.ui.body;
      float var8 = Math.min(var5, Math.max(this.compact ? 70.0F : 100.0F, (var4 - var6) * (this.compact ? 0.22F : this.docked() ? 0.30F : 0.26F))); // (the stats go under it)
      float var9 = var3 + var5 / 2.0F;
      float var10 = var4 - var8 / 2.0F;
      LobbyScreen.fill(var3, var4 - var8, var5, var8, Style.WELL);
      this.pictureArea = new float[] { var3, var4 - var8, var5, var8 };
      List<String> var11 = this.slots();
      clipTo(var3, var4 - var8, var5, var8); // (zoomed in, the ship and arcs stay inside the picture)
      ShipPicture.zoom = this.zoom;

      try {
         ArrayList var12 = new ArrayList();

         for (String var14 : var11) {
            RefitRequest.Change var15 = this.req.change(var14, false);
            String var16 = var15 != null ? var15.item : this.data.weaponIn(var14);
            if (var16 != null && !var16.isEmpty()) {
               var12.add("-1|" + var14 + "|" + var16);
            }
         }

         for (String var33 : this.data.fitSlots) {
            if (!var11.contains(var33)) {
               var12.add("-1|" + var33 + "|" + this.data.weaponIn(var33));
            }
         }

         for (String var34 : var1.fits) {
            if (!var34.startsWith("-1|")) {
               var12.add(var34);
            }
         }

         ShipPicture.draw(this.data.hullId, var1.sprite, var1.modules, var12, var9, var10, var8);
      } catch (Throwable var27) {
      } finally {
         ShipPicture.zoom = 1f;
      }

      String var28 = null;
      String arcSlot = null;
      for (String s : var11) { // the slot whose arc is shown: the one the mouse is on, else the one picked
         if (var2 != null && var2.kind == 0 && var2.id.equals(s)) arcSlot = s;
      }

      try {
         Map var31 = ShipPicture.slotPoints(this.data.hullId, var11);
         ShipHullSpecAPI var35 = this.hull();

         for (String var37 : var11) {
            float[] var17 = (float[])var31.get(var37);
            if (var17 != null) {
               WeaponSlotAPI var18 = var35 == null ? null : var35.getWeaponSlotAPI(var37);
               float var19 = var18 == null ? 7.0F : 6.0F + 3.0F * (float)var18.getSlotSize().ordinal();
               boolean var20 = var2 != null && var2.kind == 0 && var2.id.equals(var37);
               boolean var21 = this.req.change(var37, false) != null;
               boolean var22 = LobbyScreen.inside(var17[0] - var19 - 3.0F, var17[1] - var19 - 3.0F, 2.0F * var19 + 6.0F, 2.0F * var19 + 6.0F)
                  && LobbyScreen.inside(var3, var4 - var8, var5, var8);
               if (var22) arcSlot = var37;
               Color var23 = var20 ? Color.WHITE : (var21 ? Panel.GOOD : typeColor(var18));
               ring(var17[0], var17[1], var19, var23, !var20 && !var22 ? 1.5F : 2.5F, var20 ? 60 : (var22 ? 40 : 0));
               if (var17[0] >= var3 && var17[0] <= var3 + var5 && var17[1] >= var4 - var8 && var17[1] <= var4) { // (zoomed in: not one cut off)
                  this.hits.add(new RefitScreen.Hit(var17[0] - var19 - 3.0F, var17[1] - var19 - 3.0F, 2.0F * var19 + 6.0F, 2.0F * var19 + 6.0F, 3, 0, var37));
               }
               if (var22) {
                  RefitRequest.Change var24 = this.req.change(var37, false);
                  String var25 = var24 != null ? var24.item : this.data.weaponIn(var37);
                  var28 = slotKind(var18)
                     + ":  "
                     + (var25 != null && !var25.isEmpty() ? new FriendRefit.Names(this.data).item(RefitData.key(0, var25)) : "empty");
               }
            }
         }

         // The arc of the slot the mouse is on (else the one picked): its facing and width, out to its weapon's base
         // range at this zoom (an empty slot: a short wedge). Past the picture's edge it is cut off; the number says.
         float[] at = arcSlot == null ? null : (float[])var31.get(arcSlot);
         WeaponSlotAPI as = arcSlot == null || var35 == null ? null : var35.getWeaponSlotAPI(arcSlot);
         if (at != null && as != null) {
            float range = this.slotRange(arcSlot);
            float r = range > 0f ? range * ShipPicture.lastScale() : 40f;
            arcWedge(at[0], at[1], as.getAngle(), Math.max(2f, as.getArc()), r, range > 0f ? Panel.WARN : CYAN, 0.12f);
            float edge = Math.min(Math.min(at[0] - var3, var3 + var5 - at[0]), Math.min(at[1] - (var4 - var8), var4 - at[1]));
            String what = Math.round(as.getArc()) + "\u00b0 arc" + (range > 0f ? ", " + Math.round(range) + " range" + (r > edge ? " (past the edge: zoom out)" : "") : "");
            if (var28 == null) { // (the picked slot's: the hovered one's line is there already)
               RefitRequest.Change ch = this.req.change(arcSlot, false);
               String w = ch != null ? ch.item : this.data.weaponIn(arcSlot);
               var28 = slotKind(as) + ":  " + (w != null && !w.isEmpty() ? new FriendRefit.Names(this.data).item(RefitData.key(0, w)) : "empty");
            }
            var28 = var28 + "   -   " + what;
         }
      } catch (Throwable var26) {
      } finally {
         unclip();
      }

      // zoom: buttons in the picture's top right (the wheel over it does the same)
      float zb = 32.0F, zm = 56.0F, zx = var3 + var5 - (2.0F * zb + zm + 12.0F);
      this.button(zx, var4 - zb - 4.0F, zb, zb, "-", this.zoom > ZOOM_MIN ? Panel.TEXT : Panel.DIM, this.zoom > ZOOM_MIN, B_ZOOM_OUT);
      this.button(zx + zb + 4.0F, var4 - zb - 4.0F, zm, zb, Math.round(this.zoom * 100f) + "%", Panel.DIM, this.zoom != 1f, B_ZOOM_FIT);
      this.button(zx + zb + zm + 8.0F, var4 - zb - 4.0F, zb, zb, "+", this.zoom < ZOOM_MAX ? Panel.TEXT : Panel.DIM, this.zoom < ZOOM_MAX, B_ZOOM_IN);

      float var32 = var4 - var8 - 6.0F;
      return this.line(var28 != null ? var28 : "Click a ring on the ship, or a tile, to change it.", var7, var28 != null ? Panel.TEXT : Panel.DIM, var3, var32, var5)
         - 10.0F;
   }

   private void zoomBy(float f) {
      this.zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, this.zoom * f));
      if (Math.abs(this.zoom - 1f) < 0.03f) this.zoom = 1f;
   }

   /** Only what is inside this box is drawn until unclip() (in our units, as everything here is drawn). */
   private static void clipTo(float x, float y, float w, float h) {
      try {
         float f = Style.u() * org.lwjgl.opengl.Display.getWidth() / Global.getSettings().getScreenWidth();
         GL11.glEnable(GL11.GL_SCISSOR_TEST);
         GL11.glScissor(Math.round(x * f), Math.round(y * f), Math.max(0, Math.round(w * f)), Math.max(0, Math.round(h * f)));
      } catch (Throwable t) { /* unclipped */ }
   }

   private static void unclip() {
      GL11.glDisable(GL11.GL_SCISSOR_TEST);
   }

   /**
    * A slot's firing arc from its point on the picture: a wedge facing its angle (ship forward is up), as wide as its
    * arc, out to r screen units (its weapon's range at this zoom), drawn faint with a brighter edge.
    */
   private static void arcWedge(float cx, float cy, float facing, float arc, float r, Color c, float alpha) {
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      float a0 = 90f + facing - arc / 2f, steps = Math.max(8, Math.min(90, Math.round(arc / 4f)));
      float cr = c.getRed() / 255f, cg = c.getGreen() / 255f, cb = c.getBlue() / 255f;
      GL11.glColor4f(cr, cg, cb, alpha);
      GL11.glBegin(GL11.GL_TRIANGLE_FAN);
      GL11.glVertex2f(cx, cy);
      for (int i = 0; i <= steps; i++) {
         double a = Math.toRadians(a0 + arc * i / steps);
         GL11.glVertex2f(cx + (float) Math.cos(a) * r, cy + (float) Math.sin(a) * r);
      }
      GL11.glEnd();
      GL11.glColor4f(cr, cg, cb, Math.min(1f, alpha * 4f));
      GL11.glLineWidth(1.5f);
      GL11.glBegin(arc >= 359f ? GL11.GL_LINE_LOOP : GL11.GL_LINE_STRIP);
      if (arc < 359f) GL11.glVertex2f(cx, cy);
      for (int i = 0; i <= steps; i++) {
         double a = Math.toRadians(a0 + arc * i / steps);
         GL11.glVertex2f(cx + (float) Math.cos(a) * r, cy + (float) Math.sin(a) * r);
      }
      if (arc < 359f) GL11.glVertex2f(cx, cy);
      GL11.glEnd();
      GL11.glPopAttrib();
   }

   /** The range of the weapon this slot would hold (the change if any, else what it has), or -1 if none. */
   private float slotRange(String slot) {
      try {
         RefitRequest.Change c = this.req.change(slot, false);
         String w = c != null ? c.item : this.data.weaponIn(slot);
         if (w == null || w.isEmpty()) return -1f;
         WeaponSpecAPI s = Global.getSettings().getWeaponSpec(w);
         return s == null ? -1f : s.getMaxRange();
      } catch (Throwable t) {
         return -1f;
      }
   }

   private float wishListView(float var1, float var2, float var3, float var4) {
      if (WishView.wanted.isEmpty() && WishView.setAside.isEmpty()) {
         return var2;
      } else {
         FriendRefit.Names var5 = new FriendRefit.Names(this.data);
         var2 = this.foldHead(
               "l:wish",
               "Your wish list  (" + WishView.wantedCount() + ")",
               WishView.setAside.isEmpty() ? "" : WishView.setAside.size() + " set aside",
               var1,
               var2,
               var3
            )
            - 2.0F;
         if (this.isFolded("l:wish")) {
            return var2 - 6.0F;
         } else {
            int var6 = 0;

            for (Entry var8 : new ArrayList<>(WishView.wanted.entrySet())) {
               if (var2 - 40.0F < var4 || var6++ >= 6) {
                  var2 = this.ui.text("and " + (WishView.wanted.size() - var6 + 1) + " more", this.ui.body, Panel.DIM, var1, var2, var3) - 2.0F;
                  break;
               }

               float var9 = var2;
               boolean var10 = LobbyScreen.inside(var1, var2 - 22.0F, var3, 22.0F);
               var2 = Style.callout(
                     var5.item((String)var8.getKey()).replace(" LPC", "")
                        + ((Integer) var8.getValue() > 1 ? "  x" + var8.getValue() : "")
                        + (var10 ? "     (click: take it off)" : ""),
                     var10 ? Panel.WARN : Style.ACCENT,
                     var1,
                     var2,
                     var3
                  )
                  - 3.0F;
               this.hits.add(new RefitScreen.Hit(var1, var2 + 3.0F, var3, var9 - var2 - 3.0F, 6, 0, (String)var8.getKey()));
            }

            for (Entry var13 : WishView.setAside.entrySet()) {
               if (var2 - 40.0F < var4) {
                  break;
               }

               var2 = Style.callout(
                     var5.item((String)var13.getKey()).replace(" LPC", "")
                        + ((Integer) var13.getValue() > 1 ? "  x" + var13.getValue() : "")
                        + "  -  bought, set aside for you",
                     Panel.GOOD,
                     var1,
                     var2,
                     var3
                  )
                  - 3.0F;
            }

            return var2 - 8.0F;
         }
      }
   }

   private String names(RefitPlan var1, RefitRequest.Change var2) {
      String var3 = var1.before(var2);
      return var3 == null ? "" : new FriendRefit.Names(this.data).item(var3).replace(" LPC", "");
   }

   private WeaponSlotAPI slotOf(String var1) {
      try {
         return this.hull().getWeaponSlotAPI(var1);
      } catch (Throwable var3) {
         return null;
      }
   }

   // ---- loadout selectors (a mod's hidden hull mods that pick weapons: ModRefit.Loadouts on the host) ----

   private RefitData.Loadout loadout(RefitScreen.Row var1) {
      if (var1 == null || var1.kind != LOADOUT) {
         return null;
      } else {
         try {
            return this.data.loadouts.get(Integer.parseInt(var1.id));
         } catch (Throwable var3) {
            return null;
         }
      }
   }

   /** The option the plan picks: the one asked for in place of the fitted one, or the fitted one. */
   private int picked(RefitData.Loadout var1) {
      if (this.req.removeMods.contains(var1.currentMod())) {
         for (String var3 : this.req.addMods) {
            int var4 = var1.indexOf(var3);
            if (var4 >= 0 && var4 != var1.current) {
               return var4;
            }
         }
      }

      return var1.current;
   }

   /** Asks for option n: the fitted selector off, that one on (the host steps round to it). */
   private void pickLoadout(RefitData.Loadout var1, int var2) {
      this.req.addMods.removeAll(var1.mods);
      this.req.removeMods.removeAll(var1.mods);
      if (var2 != var1.current && var2 >= 0 && var2 < var1.mods.size()) {
         this.req.removeMods.add(var1.currentMod());
         this.req.addMods.add(var1.mods.get(var2));
      }
   }

   /** What an option fits: its weapons by name, and its hull where that changes. */
   private String fits(RefitData.Loadout var1, int var2, FriendRefit.Names var3) {
      StringBuilder var4 = new StringBuilder();
      String var5 = var2 < var1.hulls.size() ? var1.hulls.get(var2) : "";
      if (!var5.isEmpty() && !var5.equals(var1.hulls.get(var1.current))) {
         try {
            var4.append(Global.getSettings().getHullSpec(var5).getHullName()).append(" hull");
         } catch (Throwable var9) {
            var4.append(var5);
         }
      }

      for (String var7 : var1.slots) {
         String var8 = var1.weapon(var2, var7);
         if (var8 != null && !var8.isEmpty()) {
            var4.append(var4.length() == 0 ? "" : ", ").append(var3.item(RefitData.key(0, var8)));
         }
      }

      return var4.toString();
   }

   private void loadoutPanel(RefitScreen.Row var1, FriendRefit.Names var2, float var3, float var4, float var5) {
      RefitData.Loadout var6 = this.loadout(var1);
      if (var6 != null) {
         String var7 = this.ui.body;
         float var8 = Style.section("Loadout: " + var6.name, var3, var4, var5) - 4.0F;
         var8 = this.ui
               .text(
                  "This ship's mod picks these with a hull mod of its own, as you step through them in the game's refit screen. Pick one: the host steps the ship round to it.",
                  var7,
                  Panel.DIM,
                  var3,
                  var8,
                  var5
               )
            - 10.0F;
         int var9 = this.picked(var6);

         for (int var10 = 0; var10 < var6.mods.size() && var8 > 60.0F; var10++) {
            String var11 = var6.labels.get(var10) + (var10 == var6.current ? "   (fitted)" : (var10 == var9 ? "   (picked)" : ""));
            Color var12 = var10 == var9 ? CYAN : (var10 == var6.current ? Panel.TEXT : Panel.DIM);
            this.button(var3, var8 - 40.0F, var5, 40.0F, "", var12, var10 != var9, LOADOUT_PICK + var10);
            iconBox(picture(var6.mods.get(var10), true), var3 + 4.0F, var8 - 36.0F, 32.0F, false);
            this.line(var11, var7, var12, var3 + 44.0F, var8 - 4.0F, var5 - 50.0F);
            this.line(this.fits(var6, var10, var2), var7, Panel.DIM, var3 + 44.0F, var8 - 21.0F, var5 - 50.0F);
            var8 -= 46.0F;
         }

         if (var9 != var6.current) {
            this.button(var3, var8 - 34.0F, 80.0F, 30.0F, "UNDO", Panel.WARN, true, 4);
         }
      }
   }

   /** The hull mods this ship's hull has built in by its design (its spec), d-mods of D-hulls among them. */
   private List<String> hullBuiltIns() {
      try {
         ShipHullSpecAPI h = Global.getSettings().getHullSpec(this.data.hullId);
         List<String> l = h.getBuiltInMods();
         return l == null ? new ArrayList<String>() : l;
      } catch (Throwable t) {
         return new ArrayList<String>();
      }
   }

   /** True if a new name for the ship is typed (one the host would take: not empty, not the one it has). */
   private boolean renaming() {
      return this.req != null && this.data != null && !this.data.shipName.isEmpty() && !RefitRequest.cleanName(this.req.shipName).isEmpty()
         && !RefitRequest.cleanName(this.req.shipName).equals(this.data.shipName);
   }

   /**
    * The ship's officer: first and last name to type, and a strip of portraits (every faction's) to pick from, a page
    * at a time. Sent as the ship's name is: with the refit, or alone (no market needed); the host's rules for refits
    * decide. Returns where it ends.
    */
   private float officerEditor(float x, float y, float w, String font) {
      y = Style.section("Officer", x, y, w) - 6.0F;
      float half = (w - 8.0F) / 2.0F;
      for (int i = 0; i < 2; i++) {
         boolean first = i == 0;
         float fx = x + i * (half + 8.0F);
         boolean typing = this.typingOfficer == (first ? 1 : 2);
         String asked = first ? this.req.officerFirst : this.req.officerLast, now = first ? this.data.officerFirst : this.data.officerLast;
         String shown = typing || !asked.isEmpty() ? asked : now;
         boolean on = LobbyScreen.inside(fx, y - 34.0F, half, 34.0F);
         LobbyScreen.fill(fx, y - 34.0F, half, 34.0F, typing ? TILE_MARKED : (on ? TILE_OVER : TILE));
         LobbyScreen.outline(fx, y - 34.0F, half, 34.0F, typing ? CYAN : LobbyScreen.LINE);
         boolean changed = !asked.isEmpty() && !RefitRequest.cleanName(asked).equals(now);
         this.ui.text((shown.isEmpty() && !typing ? (first ? "First name" : "Last name") : shown) + (typing ? "_" : ""), font,
            shown.isEmpty() && !typing ? Panel.DIM : changed ? Panel.WARN : Panel.TEXT, fx + 8.0F, y - 8.0F, half - 16.0F);
         this.hits.add(new RefitScreen.Hit(fx, y - 34.0F, half, 34.0F, 4, first ? B_FIRST : B_LAST, ""));
      }
      y -= 42.0F;
      // portraits: as many as fit in a row, the officer's own first; < > for more pages
      List<String> all = portraits();
      String picked = this.req.officerPortrait.isEmpty() ? this.data.officerPortrait : this.req.officerPortrait;
      float cell = 46.0F, gap = 4.0F, arrow = 32.0F;
      int per = Math.max(1, (int) ((w - 2.0F * (arrow + gap) + gap) / (cell + gap)));
      int pages = Math.max(1, (all.size() + per - 1) / per);
      if (this.portraitPage < 0) this.portraitPage = Math.max(0, all.indexOf(picked)) / per; // (opens on the page with theirs)
      this.portraitPage = Math.max(0, Math.min(pages - 1, this.portraitPage));
      this.portraitArea = new float[] { x, y - cell, w, cell };
      this.button(x, y - cell, arrow, cell, "<", this.portraitPage > 0 ? Panel.TEXT : Panel.DIM, this.portraitPage > 0, B_PORT_PREV);
      float px = x + arrow + gap;
      for (int i = this.portraitPage * per; i < Math.min(all.size(), (this.portraitPage + 1) * per); i++) {
         String path = all.get(i);
         boolean on = LobbyScreen.inside(px, y - cell, cell, cell), sel = path.equals(picked);
         LobbyScreen.fill(px, y - cell, cell, cell, sel ? TILE_MARKED : (on ? TILE_OVER : TILE));
         SpriteAPI sp = LobbyScreen.sprite(path);
         if (sp != null) {
            sp.setSize(cell - 4.0F, cell - 4.0F);
            sp.setAlphaMult(1.0F);
            sp.renderAtCenter(px + cell / 2.0F, y - cell / 2.0F);
         }
         LobbyScreen.outline(px, y - cell, cell, cell, sel ? (path.equals(this.data.officerPortrait) ? CYAN : Panel.WARN) : LobbyScreen.LINE);
         this.hits.add(new RefitScreen.Hit(px, y - cell, cell, cell, 4, B_PORTRAIT, path));
         px += cell + gap;
      }
      this.button(x + w - arrow, y - cell, arrow, cell, ">", this.portraitPage < pages - 1 ? Panel.TEXT : Panel.DIM, this.portraitPage < pages - 1, B_PORT_NEXT);
      y -= cell + 6.0F;
      y = this.ui.text("Portraits " + (this.portraitPage + 1) + " of " + pages + (this.officerChanged() ? ".  Sent with the refit, or alone with SEND." : ".  Pick one, or type a name."),
            font, Panel.DIM, x, y, w) - 4.0F;
      if (this.officerChanged()) {
         this.button(x, y - 30.0F, 110.0F, 30.0F, "KEEP OLD", Panel.WARN, true, B_OFFICER_BACK);
         y -= 38.0F;
      }
      return y;
   }

   /** True if a new name or portrait for the ship's officer is chosen (one the host would take). */
   private boolean officerChanged() {
      if (this.req == null || this.data == null || !this.data.officerEditable()) return false;
      String f = RefitRequest.cleanName(this.req.officerFirst), l = RefitRequest.cleanName(this.req.officerLast);
      return !f.isEmpty() && !f.equals(this.data.officerFirst) || !l.isEmpty() && !l.equals(this.data.officerLast)
         || !this.req.officerPortrait.isEmpty() && !this.req.officerPortrait.equals(this.data.officerPortrait);
   }

   private static List<String> portraitList;

   /** Every portrait in this game (each faction's, men and women), in a steady order; the host takes only those it has too. */
   static List<String> portraits() {
      if (portraitList == null) portraitList = new ArrayList<String>(FriendRefit.allPortraits());
      return portraitList;
   }

   private boolean hullBuiltIn(String id) {
      return !this.data.sMods.contains(id) && !this.data.permaMods.contains(id) && !this.data.hullmods.contains(id)
         && !this.req.addMods.contains(id) && this.hullBuiltIns().contains(id);
   }

   static boolean hiddenMod(String var0) {
      try {
         HullModSpecAPI var1 = Global.getSettings().getHullModSpec(var0);
         return var1.isHidden() || var1.isHiddenEverywhere();
      } catch (Throwable var2) {
         return false;
      }
   }

   static boolean isDmod(String var0) {
      try {
         return Global.getSettings().getHullModSpec(var0).hasTag("dmod");
      } catch (Throwable var2) {
         return false;
      }
   }

   private static int rowIndex(List<RefitScreen.Row> var0, int var1, String var2) {
      for (int var3 = 0; var3 < var0.size(); var3++) {
         if (((RefitScreen.Row)var0.get(var3)).kind == var1 && ((RefitScreen.Row)var0.get(var3)).id.equals(var2)) {
            return var3;
         }
      }

      return -1;
   }

   private static Color typeColor(WeaponSlotAPI var0) {
      if (var0 == null) {
         return CYAN;
      } else {
         switch (var0.getWeaponType()) {
            case BALLISTIC:
               return new Color(255, 215, 80);
            case ENERGY:
               return new Color(110, 170, 255);
            case MISSILE:
               return new Color(130, 230, 110);
            case HYBRID:
               return new Color(255, 160, 60);
            case COMPOSITE:
               return new Color(200, 230, 90);
            case SYNERGY:
               return new Color(90, 230, 220);
            case UNIVERSAL:
               return new Color(230, 230, 230);
            default:
               return CYAN;
         }
      }
   }

   private static void ring(float var0, float var1, float var2, Color var3, float var4, int var5) {
      GL11.glPushAttrib(24581);
      GL11.glDisable(3553);
      GL11.glEnable(3042);
      GL11.glBlendFunc(770, 771);
      if (var5 > 0) {
         GL11.glColor4f((float)var3.getRed() / 255.0F, (float)var3.getGreen() / 255.0F, (float)var3.getBlue() / 255.0F, (float)var5 / 255.0F);
         GL11.glBegin(6);
         GL11.glVertex2f(var0, var1);

         for (int var6 = 0; var6 <= 20; var6++) {
            double var7 = (Math.PI * 2) * (double)var6 / 20.0;
            GL11.glVertex2f(var0 + (float)Math.cos(var7) * var2, var1 + (float)Math.sin(var7) * var2);
         }

         GL11.glEnd();
      }

      GL11.glColor4f((float)var3.getRed() / 255.0F, (float)var3.getGreen() / 255.0F, (float)var3.getBlue() / 255.0F, 0.95F);
      GL11.glLineWidth(var4);
      GL11.glBegin(2);

      for (int var9 = 0; var9 < 20; var9++) {
         double var10 = (Math.PI * 2) * (double)var9 / 20.0;
         GL11.glVertex2f(var0 + (float)Math.cos(var10) * var2, var1 + (float)Math.sin(var10) * var2);
      }

      GL11.glEnd();
      GL11.glLineWidth(1.0F);
      GL11.glPopAttrib();
   }

   private float limit(String var1, int var2, int var3, float var4, float var5, float var6) {
      Color var7 = var3 > 0 && var2 > var3 ? Panel.BAD : Panel.TEXT;
      float var8 = this.ui.text(var1, this.ui.body, Panel.DIM, var4, var5, var6 * 0.6F);
      Style.textRight(var2 + " / " + (var3 > 0 ? String.valueOf(var3) : "?"), this.ui.body, var7, var4 + var6, var5);
      Style.meter(var4, var8 - 4.0F, var6, 3.0F, (float)var2, (float)var3);
      return var8 - 6.0F;
   }

   private float pair(String var1, String var2, String var3, Color var4, float var5, float var6, float var7) {
      float var8 = this.ui.text(var1, this.ui.body, Panel.DIM, var5, var6, var7 * 0.4F);
      this.ui.text(var2, this.ui.body, var4, var5 + var7 * 0.4F, var6, var7 * 0.6F);
      Style.textRight(var3, this.ui.body, Style.FAINT, var5 + var7, var6);
      return var8;
   }

   private void tiles(List<RefitScreen.Row> var1, RefitPlan var2, FriendRefit.Names var3, float var4, float var5, float var6, float var7) {
      String var8 = this.ui.body;
      float var9 = 44.0F;
      float var10 = 26.0F;
      this.tileArea = new float[]{var4, var7, var6, var5 - var7};
      float var11 = var5 - var7;
      this.rowScroll = Math.max(0, Math.min(this.rowScroll, var1.size() - 1));

      while (this.rowScroll > 0 && this.hidden(var1, this.rowScroll)) {
         this.rowScroll--;
      }

      float var12 = 0.0F;

      int var13;
      for (var13 = this.rowScroll; var13 < var1.size(); var13++) {
         float var14 = ((RefitScreen.Row)var1.get(var13)).kind == 7 ? var10 : (this.hidden(var1, var13) ? 0.0F : var9 + 4.0F);
         if (var12 + var14 > var11) {
            break;
         }

         var12 += var14;
      }

      this.tilesShown = Math.max(1, var13 - this.rowScroll);
      if (var13 >= var1.size() && this.rowScroll > 0) {
         while (this.rowScroll > 0) {
            float var21 = ((RefitScreen.Row)var1.get(this.rowScroll - 1)).kind == 7 ? var10 : (this.hidden(var1, this.rowScroll - 1) ? 0.0F : var9 + 4.0F);
            if (var12 + var21 > var11) {
               break;
            }

            var12 += var21;
            this.rowScroll--;
         }
      }

      float var22 = var5;

      for (int var15 = this.rowScroll; var15 < var1.size(); var15++) {
         RefitScreen.Row var16 = (RefitScreen.Row)var1.get(var15);
         if (var16.kind == 7) {
            if (var22 - var10 < var7) {
               break;
            }

            boolean var17 = this.folded.contains("t:" + var16.id);
            String var18 = (var17 ? "[+]  " : "[-]  ") + var16.id + (var17 ? "   " + this.groupSummary(var1, var15, var2) : "");
            boolean var19 = LobbyScreen.inside(var4, var22 - var10, var6, var10);
            Style.text(
               var18,
               "graphics/fonts/orbitron12condensed.fnt",
               var19 ? CYAN : Style.alpha(CYAN, 200),
               var4,
               var22 - (var15 > this.rowScroll ? 8.0F : 2.0F),
               var6
            );
            this.hits.add(new RefitScreen.Hit(var4, var22 - var10, var6, var10, 7, 0, "t:" + var16.id));
            var22 -= var10;
         } else if (!this.hidden(var1, var15)) {
            if (var22 - var9 < var7) {
               break;
            }

            float var23 = var22 - var9;
            boolean var24 = var15 == this.rowAt;
            boolean var25 = LobbyScreen.inside(var4, var23, var6, var9);
            LobbyScreen.fill(var4, var23, var6, var9, var24 ? TILE_MARKED : (var25 ? TILE_OVER : TILE));
            boolean var20 = (var16.kind == 0 || var16.kind == 1) && var2.unavailable.contains((var16.kind == 1 ? "f" : "w") + var16.id);
            if (var24) {
               LobbyScreen.outline(var4, var23, var6, var9, CYAN);
               LobbyScreen.fill(var4, var23, 3.0F, var9, CYAN);
            } else if (var20) {
               LobbyScreen.fill(var4, var23, 3.0F, var9, this.docked() ? Panel.WARN : CYAN);
            } else if (this.changed(var16)) {
               LobbyScreen.fill(var4, var23, 3.0F, var9, Panel.GOOD);
            }

            this.tile(var16, var2, var3, var4, var23, var6, var9);
            this.hits.add(new RefitScreen.Hit(var4, var23, var6, var9, 0, var15, ""));
            var22 -= var9 + 4.0F;
         }
      }

      if (this.rowScroll > 0) {
         this.ui.text("more above (wheel)", var8, Panel.DIM, var4 + var6 - 130.0F, var5 + 16.0F, 130.0F);
      }

      if (var13 < var1.size()) {
         this.ui.text("more below (wheel)", var8, Panel.DIM, var4 + var6 - 130.0F, var7 + 2.0F, 130.0F);
      }
   }

   private void tile(RefitScreen.Row var1, RefitPlan var2, FriendRefit.Names var3, float var4, float var5, float var6, float var7) {
      String var8 = this.ui.body;
      String var10 = "";
      String var11 = null;
      boolean var12 = false;
      Color var13 = Panel.TEXT;
      String var9;
      switch (var1.kind) {
         case 0:
            RefitRequest.Change var21 = this.req.change(var1.id, false);
            String var26 = var21 != null ? var21.item : this.data.weaponIn(var1.id);
            var11 = var26 != null && !var26.isEmpty() ? RefitData.key(0, var26) : null;
            var9 = var11 == null ? "Empty" : var3.item(var11);
            WeaponSlotAPI var30 = null;

            try {
               var30 = this.hull().getWeaponSlotAPI(var1.id);
            } catch (Throwable var18) {
            }

            Integer var31 = var11 == null ? null : this.data.opCosts.get(var11);
            var10 = slotKind(var30) + (var31 == null ? "" : "   " + var31 + " OP");
            if (var21 != null) {
               var13 = Panel.GOOD;
               var10 = this.changeNote(var21, var2, var3);
            } else if (var11 == null) {
               var13 = Panel.DIM;
            }
            break;
         case 1:
            int var20 = Integer.parseInt(var1.id);
            RefitRequest.Change var25 = this.req.change(var1.id, true);
            String var29 = var25 != null ? var25.item : this.data.wings.get(var20);
            var11 = var29.isEmpty() ? null : RefitData.key(1, var29);
            var9 = var11 == null ? "Empty bay" : var3.item(var11).replace(" LPC", "");
            Integer var17 = var11 == null ? null : this.data.opCosts.get(var11);
            var10 = "Bay " + (var20 + 1) + (var20 < this.builtInWings() ? "  (built in)" : "") + (var17 == null ? "" : "   " + var17 + " OP");
            if (var25 != null) {
               var13 = Panel.GOOD;
               var10 = this.changeNote(var25, var2, var3);
            } else if (var11 == null || var20 < this.builtInWings()) {
               var13 = Panel.DIM;
            }
            break;
         case LOADOUT:
            RefitData.Loadout var32 = this.loadout(var1);
            if (var32 == null) {
               var9 = "";
               break;
            }

            int var33 = this.picked(var32);
            var11 = var32.mods.get(var33);
            var12 = true;
            var9 = var32.name + ":  " + var32.labels.get(var33);
            var10 = this.fits(var32, var33, var3);
            if (var33 != var32.current) {
               var13 = Panel.GOOD;
               var10 = "was " + var32.labels.get(var32.current) + "   (Left/Right to change)";
            } else {
               var10 = (var10.isEmpty() ? "" : var10 + "   ") + "(Left/Right to change)";
            }
            break;
         case 2:
            var9 = "Flux vents   " + this.req.vents + " / " + this.data.maxVents;
            var10 = "1 OP each";
            if (this.req.vents != this.data.vents) {
               var13 = Panel.GOOD;
               var10 = "was " + this.data.vents;
            }
            break;
         case 3:
            var9 = "Flux capacitors   " + this.req.caps + " / " + this.data.maxCaps;
            var10 = "1 OP each";
            if (this.req.caps != this.data.caps) {
               var13 = Panel.GOOD;
               var10 = "was " + this.data.caps;
            }
            break;
         case 4:
            var11 = var1.id;
            var12 = true;
            var9 = var3.mod(var1.id);
            Integer var14 = this.data.modCosts.get(var1.id);
            if (this.hullBuiltIn(var1.id)) {
               boolean var15b = isDmod(var1.id);
               var10 = var15b ? "D-mod (built into the hull)" : "Built into the hull";
               var13 = var15b ? Panel.BAD : Panel.DIM;
            } else if (this.data.sMods.contains(var1.id)) {
               var10 = "S-mod (built in)";
               var13 = Panel.GOOD;
            } else if (this.data.permaMods.contains(var1.id)) {
               boolean var15 = isDmod(var1.id);
               var10 = var15 ? "D-mod (permanent)" : "Permanent";
               var13 = var15 ? Panel.BAD : Panel.WARN;
            } else if (this.req.removeMods.contains(var1.id)) {
               var10 = "Taken off";
               var13 = Panel.WARN;
            } else {
               boolean var24 = this.req.addMods.contains(var1.id);
               boolean var16 = this.req.buildIn.contains(var1.id);
               var10 = (var24 ? "Added" : "Fitted") + (var16 ? ", built in: S-mod, 1 story point" : (var14 == null ? "" : "   " + var14 + " OP"));
               if (var24 || var16) {
                  var13 = Panel.GOOD;
               }
            }
            break;
         case 5:
            var9 = "+  Add a hull mod";
            var10 = "From those the host knows";
            var13 = CYAN;
            break;
         case GROUPS: {
            var9 = "Weapon groups";
            int n = 0;
            for (RefitData.Group g : this.viewGroups()) if (!g.slots.isEmpty()) n++;
            if (this.data.groups == null) { var10 = "The host's Wingman can't change them"; var13 = Panel.DIM; }
            else if (this.changed(var1)) { var10 = n + " group" + (n == 1 ? "" : "s") + ", rearranged"; var13 = Panel.GOOD; }
            else var10 = n + " group" + (n == 1 ? "" : "s") + ", as the host has them";
            break;
         }
         default:
            var9 = this.req.note.isEmpty() && !this.typingNote ? "Write a note to the host" : this.req.note + (this.typingNote ? "_" : "");
            if (this.renaming()) var9 = "New name: " + RefitRequest.cleanName(this.req.shipName) + (this.req.note.isEmpty() ? "" : "  -  " + this.req.note);
            else if (!this.data.shipName.isEmpty() && this.req.note.isEmpty() && !this.typingNote) var9 = "Rename the ship, or write a note to the host";
            var10 = "Click, then type";
            var13 = this.req.note.isEmpty() ? Panel.DIM : Panel.TEXT;
      }

      if (var11 != null && LobbyScreen.inside(var4, var5, var6, var7)) {
         Integer var22 = var12 ? this.data.modCosts.get(var11) : this.data.opCosts.get(var11);
         Tips.hover(var11, var12, this.data.hullSize, var22 == null ? -1 : var22);
      }

      float var23 = var7 - 8.0F;
      float var27 = var4 + 4.0F;
      if (var1.kind != 0 && var1.kind != 1 && var1.kind != 4 && var1.kind != LOADOUT) {
         var27 = var4 + 10.0F;
      } else {
         itemBox(var11, var12, var4 + 4.0F, var5 + 4.0F, var23, var1.kind == 4 && this.req.removeMods.contains(var1.id));
         var27 = var4 + var23 + 12.0F;
      }

      this.line(var9, var8, var13, var27, var5 + var7 - 5.0F, var6 - (var27 - var4) - 6.0F);
      this.line(var10, var8, Panel.DIM, var27, var5 + var7 / 2.0F - 1.0F, var6 - (var27 - var4) - 6.0F);
   }

   private String changeNote(RefitRequest.Change var1, RefitPlan var2, FriendRefit.Names var3) {
      String var4 = var2.before(var1);
      String var5 = var2.from(var1);
      String var6 = var1.item.isEmpty() ? "" : ("any".equals(var5) ? "not to be had here" : "from " + var3.source(var5));
      if (var4 == null) {
         return "new, " + var6;
      } else {
         String var7 = var1.to.isEmpty() ? "cargo" : var1.to;
         return "was "
            + var3.item(var4).replace(" LPC", "")
            + (this.data.market(var7) != null ? ", sold at " : ", to ")
            + var3.source(var7)
            + (var6.isEmpty() ? "" : "; " + var6);
      }
   }

   private static String slotKind(WeaponSlotAPI var0) {
      if (var0 == null) {
         return "slot";
      } else {
         try {
            return var0.getSlotSize().name().charAt(0)
               + var0.getSlotSize().name().substring(1).toLowerCase()
               + " "
               + var0.getWeaponType().name().toLowerCase().replace('_', ' ')
               + (var0.isHardpoint() ? " hardpoint" : " turret");
         } catch (Throwable var2) {
            return "slot";
         }
      }
   }

   private void side(RefitScreen.Row var1, RefitPlan var2, FriendRefit.Names var3, float var4, float var5, float var6, float var7) {
      String var8 = this.ui.body;
      if (var1 != null) {
         switch (var1.kind) {
            case 0:
            case 1:
               boolean var29 = var1.kind == 1 && Integer.parseInt(var1.id) < this.builtInWings();
               WeaponSlotAPI var32 = null;
               if (var1.kind == 0) {
                  try {
                     var32 = this.hull().getWeaponSlotAPI(var1.id);
                  } catch (Throwable var16) {
                  }
               }

               float var26 = Style.section(var1.kind == 0 ? slotKind(var32) : "Fighter bay " + (Integer.parseInt(var1.id) + 1), var4, var5, var6) - 4.0F;
               if (var29) {
                  this.ui.text("This bay's wing is built into the hull.", var8, Panel.DIM, var4, var26, var6);
                  return;
               }

               RefitRequest.Change var39 = this.req.change(var1.id, var1.kind == 1);
               String var40 = var39 == null ? null : var2.before(var39);
               float var41 = var4;
               if (var40 != null) {
                  String var15 = var39.to.isEmpty() ? "cargo" : var39.to;
                  var41 = this.button(
                        var4,
                        var26 - 28.0F,
                        Math.min(var6 * 0.68F, 300.0F),
                        28.0F,
                        var3.item(var40).replace(" LPC", "") + " goes to:  " + var3.source(var15) + "  >",
                        Panel.TEXT,
                        true,
                        3
                     )
                     + 8.0F;
               }

               if (var39 != null) {
                  this.button(var41, var26 - 28.0F, 80.0F, 28.0F, "UNDO", Panel.WARN, true, 4);
               }

               if (var40 != null || var39 != null) {
                  var26 -= 38.0F;
               }

               this.tabsAndCards(var1, var3, var4, var26, var6, var7);
               return;
            case 2:
            case 3:
               float var24 = Style.section(var1.kind == 2 ? "Flux vents" : "Flux capacitors", var4, var5, var6) - 8.0F;
               int var28 = var1.kind == 2 ? this.req.vents : this.req.caps;
               int var31 = var1.kind == 2 ? this.data.maxVents : this.data.maxCaps;
               float var34 = this.button(var4, var24 - 40.0F, 54.0F, 40.0F, "-5", Panel.TEXT, var28 > 0, 5) + 6.0F;
               var34 = this.button(var34, var24 - 40.0F, 54.0F, 40.0F, "-", Panel.TEXT, var28 > 0, 6) + 10.0F;
               this.ui.text(var28 + " / " + var31, "graphics/fonts/orbitron24aabold.fnt", Panel.TEXT, var34, var24 - 6.0F, 120.0F);
               var34 += 110.0F;
               var34 = this.button(var34, var24 - 40.0F, 54.0F, 40.0F, "+", Panel.TEXT, var31 <= 0 || var28 < var31, 7) + 6.0F;
               var34 = this.button(var34, var24 - 40.0F, 54.0F, 40.0F, "+5", Panel.TEXT, var31 <= 0 || var28 < var31, 8) + 10.0F;
               if (this.changed(var1)) {
                  this.button(var34, var24 - 40.0F, 80.0F, 40.0F, "UNDO", Panel.WARN, true, 4);
               }

               var24 -= 56.0F;
               this.ui
                  .text(
                     "Each costs 1 ordnance point. The most this ship can have, with the host's skills: "
                        + var31
                        + ". It had "
                        + (var1.kind == 2 ? this.data.vents : this.data.caps)
                        + ".",
                     var8,
                     Panel.DIM,
                     var4,
                     var24,
                     var6
                  );
               return;
            case 4:
               float var20 = Style.section("Hull mod", var4, var5, var6) - 4.0F;
               var20 = this.ui.text(var3.mod(var1.id), "graphics/fonts/orbitron20aabold.fnt", CYAN, var4, var20, var6) - 8.0F;
               iconBox(picture(var1.id, true), var4, var20 - 64.0F, 64.0F, false);
               String var27 = "";

               try {
                  HullModSpecAPI var11 = Global.getSettings().getHullModSpec(var1.id);
                  Integer var12 = this.data.modCosts.get(var1.id);
                  var27 = (var12 == null ? "" : var12 + " ordnance points on this hull.")
                     + (this.data.noBuildIn.contains(var1.id) ? " Can't be built in." : "")
                     + (var11.getManufacturer() != null && !var11.getManufacturer().isEmpty() ? " " + var11.getManufacturer() + "." : "");
               } catch (Throwable var17) {
               }

               this.ui.text(var27, var8, Panel.DIM, var4 + 74.0F, var20, var6 - 74.0F);
               var20 -= 76.0F;
               if (this.hullBuiltIn(var1.id)) {
                  Style.callout(isDmod(var1.id) ? "A D-mod built into this hull: it stays." : "Built into this hull by its design: it stays.",
                     isDmod(var1.id) ? Panel.BAD : Panel.DIM, var4, var20, var6);
                  return;
               } else if (this.data.sMods.contains(var1.id)) {
                  this.ui.text("Built in (an S-mod): it stays.", var8, Panel.TEXT, var4, var20, var6);
                  return;
               } else {
                  if (this.data.permaMods.contains(var1.id)) {
                     Style.callout(
                        isDmod(var1.id) ? "A D-mod: it stays. Restoring the ship is done by the host." : "Permanent: it stays.",
                        isDmod(var1.id) ? Panel.BAD : Panel.WARN,
                        var4,
                        var20,
                        var6
                     );
                     return;
                  }

                  boolean var30 = this.req.removeMods.contains(var1.id);
                  boolean var33 = this.req.addMods.contains(var1.id);
                  boolean var13 = this.req.buildIn.contains(var1.id);
                  float var14 = this.button(
                        var4, var20 - 34.0F, 150.0F, 34.0F, var33 ? "REMOVE" : (var30 ? "PUT BACK" : "TAKE OFF"), var30 ? Panel.GOOD : Panel.WARN, true, 9
                     )
                     + 8.0F;
                  if (!this.data.noBuildIn.contains(var1.id) && !var30) {
                     var14 = this.button(
                           var14, var20 - 34.0F, 200.0F, 34.0F, var13 ? "DON'T BUILD IN" : "BUILD IN (1 SP)", var13 ? Panel.WARN : Panel.GOOD, true, 10
                        )
                        + 8.0F;
                  }

                  if (this.changed(var1) && !var33) {
                     this.button(var14, var20 - 34.0F, 90.0F, 34.0F, "UNDO", Panel.WARN, true, 4);
                  }

                  var20 -= 48.0F;
                  this.ui
                     .text(
                        "Building in makes it an S-mod: permanent, free of ordnance points, 1 story point. Whether a hull mod suits this ship is for the host to judge.",
                        var8,
                        Panel.DIM,
                        var4,
                        var20,
                        var6
                     );
                  return;
               }
            case GROUPS:
               this.groupsPanel(var2, var3, var4, var5, var6, var7);
               return;
            case LOADOUT:
               this.loadoutPanel(var1, var3, var4, var5, var6);
               return;
            case 5:
               float var19 = Style.section("Add a hull mod", var4, var5, var6) - 4.0F;
               this.tabsAndCards(var1, var3, var4, var19, var6, var7);
               return;
            default:
               float var9 = var5;
               if (!this.data.shipName.isEmpty()) { // the ship's name: changed as its refit is (an older host sends none)
                  var9 = Style.section("Ship name", var4, var9, var6) - 6.0F;
                  boolean on = LobbyScreen.inside(var4, var9 - 34.0F, var6, 34.0F);
                  String shown = this.typingName || !this.req.shipName.isEmpty() ? this.req.shipName : this.data.shipName;
                  LobbyScreen.fill(var4, var9 - 34.0F, var6, 34.0F, this.typingName ? TILE_MARKED : (on ? TILE_OVER : TILE));
                  LobbyScreen.outline(var4, var9 - 34.0F, var6, 34.0F, this.typingName ? CYAN : LobbyScreen.LINE);
                  this.ui.text(shown + (this.typingName ? "_" : ""), var8, this.renaming() ? Panel.WARN : Panel.TEXT, var4 + 8.0F, var9 - 8.0F, var6 - 16.0F);
                  this.hits.add(new RefitScreen.Hit(var4, var9 - 34.0F, var6, 34.0F, 4, B_NAME, ""));
                  var9 -= 42.0F;
                  if (this.renaming()) {
                     this.ui.text("Was " + this.data.shipName + ". Sent with the refit, or on its own with SEND (no market needed).", var8, Panel.DIM, var4, var9, var6);
                     var9 -= 22.0F;
                     this.button(var4, var9 - 30.0F, 110.0F, 30.0F, "KEEP OLD", Panel.WARN, true, B_NAME_BACK);
                     var9 -= 40.0F;
                  }
                  var9 -= 6.0F;
               }
               if (this.data.officerEditable()) var9 = this.officerEditor(var4, var9, var6, var8) - 6.0F;
               var9 = Style.section("Note to the host", var4, var9, var6) - 6.0F;
               boolean var10 = LobbyScreen.inside(var4, var9 - 60.0F, var6, 60.0F);
               LobbyScreen.fill(var4, var9 - 60.0F, var6, 60.0F, this.typingNote ? TILE_MARKED : (var10 ? TILE_OVER : TILE));
               LobbyScreen.outline(var4, var9 - 60.0F, var6, 60.0F, this.typingNote ? CYAN : LobbyScreen.LINE);
               this.ui
                  .text(
                     this.req.note.isEmpty() && !this.typingNote ? "Click here and type a short note." : this.req.note + (this.typingNote ? "_" : ""),
                     var8,
                     this.req.note.isEmpty() && !this.typingNote ? Panel.DIM : Panel.TEXT,
                     var4 + 8.0F,
                     var9 - 6.0F,
                     var6 - 16.0F
                  );
               this.hits.add(new RefitScreen.Hit(var4, var9 - 60.0F, var6, 60.0F, 4, 11, ""));
               var9 -= 70.0F;
               if (!this.req.note.isEmpty()) {
                  this.button(var4, var9 - 30.0F, 90.0F, 30.0F, "CLEAR", Panel.WARN, true, 12);
               }
         }
      }
   }

   private void tabsAndCards(RefitScreen.Row var1, FriendRefit.Names var2, float var3, float var4, float var5, float var6) {
      String var7 = this.ui.body;
      float var8 = this.searchBox(var1, var3, var4, var5) - 8.0F;
      List var9 = this.sources(var1, var2);
      if (var9.size() > 1 || !this.tab.isEmpty()) {
         float var10 = var3;
         List<String> var11 = new ArrayList<String>();
         var11.add("");
         var11.addAll(var9);

         for (String var13 : var11) {
            String var14 = var13.isEmpty() ? "All" : var2.source(var13);
            if (!var14.isEmpty()) {
               var14 = Character.toUpperCase(var14.charAt(0)) + var14.substring(1);
            }

            var14 = fit(var14, var7, var5 - 18.0F); // one line, cut only if wider than the whole column
            LabelAPI var15 = this.ui.label(var14, var7, Panel.TEXT, 4000.0F);
            float var16 = Math.min(var5, var15.computeTextWidth(var14) + 18.0F);
            if (var10 + var16 > var3 + var5 && var10 > var3) {
               var10 = var3;
               var8 -= 28.0F;
            }

            boolean var17 = this.tab.equals(var13);
            boolean var18 = LobbyScreen.inside(var10, var8 - 24.0F, var16, 24.0F);
            LobbyScreen.fill(var10, var8 - 24.0F, var16, 24.0F, var17 ? TILE_MARKED : (var18 ? TILE_OVER : TILE));
            LobbyScreen.outline(var10, var8 - 24.0F, var16, 24.0F, var17 ? CYAN : LobbyScreen.LINE);
            this.ui.text(var14, var7, var17 ? Color.WHITE : Panel.TEXT, var10 + 9.0F, var8 - 4.0F, var16 + 40.0F);
            this.hits.add(new RefitScreen.Hit(var10, var8 - 24.0F, var16, 24.0F, 2, 0, var13));
            var10 += var16 + 6.0F;
         }

         var8 -= 32.0F;
      }

      List var39 = this.options(var1, var2, true);
      if (var1.kind == 0 || var1.kind == 1) {
         List<String> shownKeys = new ArrayList<String>();
         for (Object o : var39) shownKeys.add(((RefitScreen.Option)o).key);
         var8 = this.filterBlock(RefitFilter.of(var1.kind == 1), var3, var8, var5, shownKeys) - 4.0F;
      }
      if (var39.isEmpty() || var39.size() == 1 && ((RefitScreen.Option)var39.get(0)).key == null && var1.kind != 5) {
         this.ui
            .text(
               (var1.kind == 0 || var1.kind == 1) && RefitFilter.of(var1.kind == 1).active() > 0
                  ? "Nothing here passes the filters" + (this.search.trim().isEmpty() ? "" : " and the search") + ". RESET (above) shows everything again."
                  : !this.search.trim().isEmpty()
                  ? "Nothing matches \"" + this.search.trim() + "\"."
                  : (
                     var1.kind == 5
                        ? "No other hull mods are known to the host."
                        : "Nothing the host has fits here." + (this.availableOnly ? " Untick AVAILABLE to see everything that fits, and wish for it." : "")
                  ),
               var7,
               Panel.DIM,
               var3,
               var8 - (var39.isEmpty() ? 0.0F : 66.0F),
               var5
            );
         if (var39.isEmpty()) {
            return;
         }
      }

      float var40 = 8.0F;
      float var41 = (var5 - var40) / 2.0F;
      boolean items = var1.kind == 0 || var1.kind == 1;
      float var42 = items ? 74.0F : 58.0F;
      int var43 = Math.min(var39.size(), this.shownMax);
      this.moreLeft = var39.size() - var43;
      byte var44 = 2;
      int var45 = Math.max(1, (int)((var8 - var6 + var40) / (var42 + var40)));
      int var46 = (var43 + var44 - 1) / var44 + (this.moreLeft > 0 ? 1 : 0);
      this.maxCardScroll = Math.max(0, var46 - var45);
      this.cardScroll = Math.max(0, Math.min(this.cardScroll, this.maxCardScroll));
      this.cardArea = new float[]{var3, var6, var5, var8 - var6};
      RefitRequest.Change var47 = var1.kind != 0 && var1.kind != 1 ? null : this.req.change(var1.id, var1.kind == 1);
      String var19 = var47 != null ? (var47.item.isEmpty() ? null : RefitData.key(var1.kind == 1 ? 1 : 0, var47.item) + "|" + var47.from) : "";

      for (int var20 = this.cardScroll * var44; var20 < var43 && var20 < (this.cardScroll + var45) * var44; var20++) {
         RefitScreen.Option var21 = (RefitScreen.Option)var39.get(var20);
         int var22 = (var20 - this.cardScroll * var44) % var44;
         int var23 = (var20 - this.cardScroll * var44) / var44;
         float var24 = var3 + (float)var22 * (var41 + var40);
         float var25 = var8 - (float)(var23 + 1) * (var42 + var40) + var40;
         boolean var26 = LobbyScreen.inside(var24, var25, var41, var42);
         boolean var27 = var21.key == null
            ? var47 != null && var47.item.isEmpty()
            : (var21.key + "|" + var21.from).equals(var19)
               || (var21.elsewhere || !var21.usable) && var47 != null && "any".equals(var47.from) && var19 != null && var19.startsWith(var21.key + "|");
         if (var26 && var21.key != null) {
            Integer var28 = var1.kind == 5 ? this.data.modCosts.get(var21.key) : this.data.opCosts.get(var21.key);
            Tips.hover(var21.key, var1.kind == 5, this.data.hullSize, var28 == null ? -1 : var28);
         }

         LobbyScreen.fill(var24, var25, var41, var42, var27 ? TILE_MARKED : (var26 && var21.usable ? TILE_OVER : TILE));
         LobbyScreen.outline(var24, var25, var41, var42, var27 ? Panel.GOOD : (var26 && var21.usable ? CYAN : LobbyScreen.LINE));
         Color var30 = var21.usable ? Panel.TEXT : Panel.DIM;
         String var29;
         String var51;
         if (var21.key == null) {
            var51 = var1.kind == 1 ? "Leave the bay empty" : "Leave it empty";
            var29 = "The one there now comes out";
            var30 = Panel.DIM;
         } else if (var21.elsewhere) {
            var51 = var21.name == null ? var21.key : var21.name.replace(" LPC", "");
            Integer var31 = WishView.wanted.get(var21.key);
            var29 = var31 == null ? "Not to be had here" : "On your wish list (" + var31 + ")";
            var30 = Style.FAINT;
         } else if (var1.kind == 5) {
            Integer var52 = this.data.modCosts.get(var21.key);
            var51 = var2.mod(var21.key);
            var29 = var52 == null ? "" : var52 + " OP";
         } else {
            Integer var53 = this.data.opCosts.get(var21.key);
            var51 = var2.item(var21.key).replace(" LPC", "");
            var29 = (var53 == null ? "" : var53 + " OP   ")
               + (var21.price > 0.0F ? grouped((long)Math.round(var21.price)) + " cr   " : "")
               + var2.source(var21.from)
               + " ("
               + var21.count
               + ")";
         }

         float var54 = Math.min(var42 - 10.0F, 52.0F);
         if (var21.key != null) {
            itemBox(var21.key, var1.kind == 5, var24 + 5.0F, var25 + (var42 - var54) / 2.0F, var54, !var21.usable);
         }

         float var32 = var24 + (var21.key != null ? var54 + 12.0F : 10.0F);
         float var33 = var41 - (var32 - var24) - 6.0F;
         if (!var21.usable && !var21.elsewhere) {
            var33 -= Style.width("LOCKED", "graphics/fonts/orbitron12condensed.fnt") + 16.0F;
         }

         if (!var21.usable && !var21.elsewhere) {
            Style.chip("locked", Panel.WARN, var24 + var41 - Style.width("LOCKED", "graphics/fonts/orbitron12condensed.fnt") - 16.0F, var25 + var42 - 6.0F);
         }

         boolean var34 = var21.key != null && var1.kind != 5 && (var21.elsewhere || !var21.usable);
         float var35 = 58.0F;
         float lh = Style.lineHeight(var7);
         this.line(var51, var7, var30, var32, var25 + var42 - 6.0F, var33);
         if (items) {
            // name, then OP / price / source, then the stats: the WISH button sits under the second line, by the third
            this.line(var29, var7, Panel.DIM, var32, var25 + var42 - 8.0F - lh, var41 - (var32 - var24) - 6.0F);
            if (var21.key != null) this.line(quickStats(var21.key), var7, Style.FAINT, var32, var25 + var42 - 10.0F - 2.0F * lh, var41 - (var32 - var24) - 6.0F - (var34 ? var35 + 6.0F : 0.0F));
         } else {
            this.line(var29, var7, Panel.DIM, var32, var25 + var42 / 2.0F - 2.0F, var41 - (var32 - var24) - 6.0F - (var34 ? var35 + 6.0F : 0.0F));
         }
         this.hits.add(new RefitScreen.Hit(var24, var25, var41, var42, 1, var20, ""));
         if (var34) {
            float var36 = var24 + var41 - var35 - 5.0F;
            float var37 = var25 + 5.0F;
            boolean var38 = LobbyScreen.inside(var36, var37, var35, 22.0F);
            Style.button(var36, var37, var35, 22.0F, "WISH", Panel.GOOD, true, var38);
            this.hits.add(new RefitScreen.Hit(var36, var37, var35, 22.0F, 5, 0, var21.key));
         }
      }

      int var48 = (var43 + var44 - 1) / var44;
      if (this.moreLeft > 0 && var48 >= this.cardScroll && var48 < this.cardScroll + var45) {
         float var49 = var8 - (float)(var48 - this.cardScroll + 1) * (var42 + var40) + var40;
         boolean var50 = LobbyScreen.inside(var3, var49, var5, var42);
         Style.button(
            var3, var49 + 12.0F, var5, var42 - 24.0F, "Show " + Math.min(20, this.moreLeft) + " more  (" + this.moreLeft + " not shown)", CYAN, true, var50
         );
         this.hits.add(new RefitScreen.Hit(var3, var49, var5, var42, 4, 15, ""));
      }

      if (var46 > var45) {
         this.ui
            .text(
               Math.min(var43, (this.cardScroll + var45) * var44)
                  + " of "
                  + var39.size()
                  + (this.moreLeft > 0 ? " (the wheel, at the end, shows more)" : "  (wheel to scroll)"),
               var7,
               Panel.DIM,
               var3,
               var6 + 2.0F,
               var5
            );
      }
   }

   /**
    * Refit Filters' filters and sort on the list shown for a slot or bay ("leave it empty" stays first): what the host
    * can take before what is locked, before what is only to be wished for (as the list always was); within each, a
    * search's name matches before its design type or mod matches, then the sort row's order (by name: cheapest first
    * among the same item from several places).
    */
   private List<RefitScreen.Option> filterAndSort(List<RefitScreen.Option> list, RefitScreen.Row row, final FriendRefit.Names names) {
      final RefitFilter f = RefitFilter.of(row.kind == 1);
      RefitScreen.Option empty = null;
      List<RefitScreen.Option> out = new ArrayList<RefitScreen.Option>();
      for (RefitScreen.Option o : list) {
         if (o.key == null) empty = o;
         else if (!f.hides(o.key)) out.add(o);
      }
      final boolean byName = f.sort == 0;
      final Map<String, Float> value = new java.util.HashMap<String, Float>();
      if (!byName) for (RefitScreen.Option o : out) if (!value.containsKey(o.key)) value.put(o.key, f.sortValue(o.key, this.data.opCosts));
      final String[] words = this.search.trim().isEmpty() ? new String[0] : this.search.toLowerCase().trim().split("\\s+");
      final Map<String, Boolean> byNameMatch = new java.util.HashMap<String, Boolean>();
      if (words.length > 0) {
         for (RefitScreen.Option o : out) {
            String n = (optionName(o, names) + " " + o.key).toLowerCase();
            boolean all = true;
            for (String w : words) if (!n.contains(w)) { all = false; break; }
            byNameMatch.put(o.key, all);
         }
      }
      Collections.sort(out, new Comparator<RefitScreen.Option>() {
         public int compare(RefitScreen.Option a, RefitScreen.Option b) {
            int ga = a.usable ? 0 : a.elsewhere ? 2 : 1, gb = b.usable ? 0 : b.elsewhere ? 2 : 1;
            if (ga != gb) return ga - gb;
            if (words.length > 0) {
               boolean ma = Boolean.TRUE.equals(byNameMatch.get(a.key)), mb = Boolean.TRUE.equals(byNameMatch.get(b.key));
               if (ma != mb) return ma ? -1 : 1;
            }
            int c = byName ? optionName(a, names).compareToIgnoreCase(optionName(b, names)) : Float.compare(value.get(a.key), value.get(b.key));
            if (f.descending) c = -c;
            if (c != 0) return c;
            if (!byName) {
               c = optionName(a, names).compareToIgnoreCase(optionName(b, names));
               if (c != 0) return c;
            }
            return Float.compare(a.price, b.price);
         }
      });
      if (empty != null) out.add(0, empty);
      return out;
   }

   private static String optionName(RefitScreen.Option o, FriendRefit.Names names) {
      return o.name != null ? o.name : names.item(o.key);
   }

   /** Refit Filters' damage type colours. */
   private static final Color[] DAMAGE = { new Color(199, 182, 158), new Color(208, 52, 56), new Color(125, 194, 255), new Color(255, 255, 131) };

   /** One of the filter rows' buttons: lit in its colour when on. */
   private void filterChip(float x, float y, float w, float h, String label, boolean on, Color c, int index) {
      boolean over = LobbyScreen.inside(x, y, w, h);
      LobbyScreen.fill(x, y, w, h, on ? Style.alpha(c, 60) : (over ? TILE_OVER : new Color(0, 0, 0, 80)));
      LobbyScreen.outline(x, y, w, h, on ? c : (over ? CYAN : LobbyScreen.LINE));
      float lh = Style.lineHeight(SMALL);
      Style.text(label, SMALL, on ? Color.WHITE : (over ? Panel.TEXT : Style.FAINT), x + (w - Style.width(label, SMALL)) / 2f, y + h - (h - lh) / 2f, w + 20f);
      this.hits.add(new RefitScreen.Hit(x, y, w, h, H_FILTER, index, ""));
   }

   /**
    * Refit Filters' rows over the weapon or wing cards: a head (click to fold; how many filters are on; RESET), the
    * toggles (wrapping), the slider for one stat with its stat buttons, and the sort row. Returns the y under them.
    */
   private float filterBlock(RefitFilter f, float x, float top, float w, List<String> shownKeys) {
      float h = 22f, gap = 4f, lh = Style.lineHeight(SMALL);
      if (!this.filtersFoldSet) {
         this.filtersFoldSet = true;
         this.filtersFolded = this.compact; // a short screen keeps its room for the cards
      }
      // the slider follows the mouse while its button is held after a click on it
      if (this.sliderDrag != 0) {
         if (org.lwjgl.input.Mouse.isButtonDown(0) && this.sliderTrack != null && !this.filtersFolded) {
            float v = f.valueAt((Style.mx() - this.sliderTrack[0]) / this.sliderTrack[1]);
            float was = this.sliderDrag == 2 ? f.hi[f.stat] : f.lo[f.stat];
            if (v != was) {
               f.setLimit(this.sliderDrag == 2, v);
               this.cardScroll = 0;
               this.optAt = 0;
            }
         } else {
            this.sliderDrag = 0;
         }
      }
      int n = f.active();
      String head = (this.filtersFolded ? "[+]  " : "[-]  ") + "FILTERS & SORT";
      float hw = Style.width(head, SMALL) + 12f;
      boolean overHead = LobbyScreen.inside(x, top - h, hw, h);
      Style.text(head, SMALL, overHead ? Color.WHITE : CYAN, x + 2f, top - (h - lh) / 2f, hw + 20f);
      this.hits.add(new RefitScreen.Hit(x, top - h, hw, h, H_FILTER, F_FOLD, ""));
      float right = x + w;
      if (n > 0 || f.sorted()) {
         float bw = Style.width("RESET", SMALL) + 24f;
         right -= bw;
         boolean over = LobbyScreen.inside(right, top - h, bw, h);
         Style.button(right, top - h, bw, h, "RESET", Panel.WARN, true, over);
         this.hits.add(new RefitScreen.Hit(right, top - h, bw, h, H_FILTER, F_RESET, ""));
         right -= 8f;
      }
      String note = this.filtersFolded
         ? (n > 0 ? n + (n == 1 ? " filter on" : " filters on") : "")
            + (f.sorted() ? (n > 0 ? ",  " : "") + "sorted by " + f.sorts[f.sort] + (f.descending ? " (high first)" : " (low first)") : "")
         : "Click: only that.  Shift+click: toggle.";
      if (!note.isEmpty() && right - (x + hw) > 40f) {
         this.line(note, this.ui.body, this.filtersFolded ? Panel.WARN : Style.FAINT, x + hw + 6f, top - (h - Style.lineHeight(this.ui.body)) / 2f, right - (x + hw) - 10f);
      }
      float y = top - h - gap;
      if (this.filtersFolded) {
         this.sliderTrack = null;
         return y;
      }
      // the toggles, a little apart group from group, wrapping when the column is narrow
      float cx = x;
      for (int i = 0; i < f.labels.length; i++) {
         float cw = Style.width(f.labels[i], SMALL) + 16f;
         if (i > 0 && f.groups[i] != f.groups[i - 1]) cx += 8f;
         float need = cw; // a group starting goes to the next line whole, if it fits there
         if (i == 0 || f.groups[i] != f.groups[i - 1]) {
            need = 0f;
            for (int k = i; k < f.labels.length && f.groups[k] == f.groups[i]; k++) need += Style.width(f.labels[k], SMALL) + 20f;
            need = Math.min(need - 4f, w);
         }
         if (cx + need > x + w && cx > x) {
            cx = x;
            y -= h + gap;
         }
         Color c = f.groups[i] == 0 && i < DAMAGE.length ? DAMAGE[i] : CYAN;
         this.filterChip(cx, y - h, cw, h, f.labels[i], f.on[i], c, F_TOGGLE + i);
         cx += cw + 4f;
      }
      y -= h + gap;
      // the slider: which stat, the track with its two ends, the limits in words
      cx = x;
      for (int i = 0; i < f.stats.length; i++) {
         float cw = Style.width(f.stats[i], SMALL) + 16f;
         this.filterChip(cx, y - h, cw, h, f.stats[i], i == f.stat, CYAN, F_STAT + i);
         cx += cw + 4f;
      }
      String limits = f.rangeText(f.stat);
      float textW = Math.max(Style.width("1500 or more", this.ui.body), Style.width(limits, this.ui.body)) + 8f;
      float tx = cx + 14f, tw = x + w - textW - 14f - tx;
      if (tw < 90f) { // no room beside the buttons: the track goes under them
         y -= h + gap;
         tx = x + 10f;
         tw = w - textW - 24f;
      }
      float mid = y - h / 2f;
      float[] sc = f.scales[f.stat];
      int steps = Math.round((sc[1] - sc[0]) / sc[2]);
      LobbyScreen.fill(tx, mid - 1f, tw, 2f, LobbyScreen.LINE);
      if (steps > 0 && steps <= 40) {
         for (int k = 0; k <= steps; k++) LobbyScreen.fill(tx + tw * k / steps - 0.5f, mid - 4f, 1f, 8f, Style.alpha(LobbyScreen.LINE, 70));
      }
      float a = tx + tw * f.fraction(f.lo[f.stat]), b = tx + tw * f.fraction(f.hi[f.stat]);
      LobbyScreen.fill(a, mid - 2f, Math.max(1f, b - a), 4f, CYAN);
      boolean overTrack = LobbyScreen.inside(tx - 8f, y - h, tw + 16f, h);
      for (int e = 0; e < 2; e++) {
         float hx = e == 0 ? a : b;
         boolean held = this.sliderDrag == e + 1;
         LobbyScreen.fill(hx - 4f, mid - 8f, 8f, 16f, held ? Color.WHITE : (overTrack ? CYAN : Style.alpha(CYAN, 200)));
      }
      this.sliderTrack = new float[] { tx, tw };
      this.hits.add(new RefitScreen.Hit(tx - 8f, y - h, tw + 16f, h, H_FILTER, F_SLIDER, ""));
      Style.text(limits, this.ui.body, limits.equals("any") ? Style.FAINT : Panel.TEXT, tx + tw + 14f, y - (h - Style.lineHeight(this.ui.body)) / 2f, textW + 20f);
      y -= h + gap;
      // the sort row
      Style.text("SORT", SMALL, Style.DIM, x + 2f, y - (h - lh) / 2f, 60f);
      cx = x + Style.width("SORT", SMALL) + 12f;
      for (int i = 0; i < f.sorts.length; i++) {
         boolean onIt = i == f.sort;
         String label = f.sorts[i] + (onIt ? (f.descending ? " v" : " ^") : "");
         float cw = Style.width(f.sorts[i] + " v", SMALL) + 14f;
         if (cx + cw > x + w && cx > x) {
            cx = x;
            y -= h + gap;
         }
         this.filterChip(cx, y - h, cw, h, label, onIt, CYAN, F_SORT + i);
         cx += cw + 4f;
      }
      y -= h + gap;
      // the TAGS chips: the tags of what is listed, most common first (at most two lines); a click adds "#tag" to the
      // search (only items with that tag), again takes it out
      this.tagChips.clear();
      java.util.Set<String> chosen = this.chosenTags();
      List<String> tags = RefitFilter.chipTags(shownKeys, chosen, 40);
      if (!tags.isEmpty()) {
         Style.text("TAGS", SMALL, Style.DIM, x + 2f, y - (h - lh) / 2f, 60f);
         cx = x + Style.width("SORT", SMALL) + 12f;
         int lines = 1;
         for (String tag : tags) {
            boolean onIt = chosen.contains(tag);
            int count = RefitFilter.countWith(shownKeys, tag);
            String label = tag.replace('_', ' ') + (onIt ? "" : "  " + count);
            float cw = Style.width(label, SMALL) + 14f;
            if (cx + cw > x + w && cx > x) {
               if (++lines > 2) break;
               cx = x;
               y -= h + gap;
            }
            this.filterChip(cx, y - h, cw, h, label, onIt, Panel.WARN, F_TAG + this.tagChips.size());
            this.tagChips.add(tag);
            cx += cw + 4f;
         }
         y -= h + gap;
      }
      return y;
   }

   /** A click on the filter rows. */
   private void filterClick(RefitScreen.Row row, int index, float mx) {
      if (index == F_FOLD) {
         this.filtersFolded = !this.filtersFolded;
         return;
      }
      if (row == null || row.kind != 0 && row.kind != 1) return;
      if (index >= F_TAG) {
         int i = index - F_TAG;
         if (i < this.tagChips.size()) this.toggleTag(this.tagChips.get(i));
         this.cardScroll = 0;
         this.optAt = 0;
         return;
      }
      RefitFilter f = RefitFilter.of(row.kind == 1);
      if (index == F_RESET) {
         f.reset();
      } else if (index == F_SLIDER) {
         if (this.sliderTrack == null) return;
         float frac = (mx - this.sliderTrack[0]) / this.sliderTrack[1];
         float v = f.valueAt(frac);
         float dl = Math.abs(f.fraction(f.lo[f.stat]) - frac), dh = Math.abs(f.fraction(f.hi[f.stat]) - frac);
         // the nearer end; with both ends at one place, the side the click is on
         boolean upper = dh < dl || (dh == dl && frac > f.fraction(f.hi[f.stat]));
         f.setLimit(upper, v);
         this.sliderDrag = upper ? 2 : 1;
      } else if (index >= F_SORT) {
         f.sortBy(index - F_SORT);
      } else if (index >= F_STAT) {
         f.stat = Math.max(0, Math.min(f.stats.length - 1, index - F_STAT));
      } else {
         f.toggle(index - F_TOGGLE);
      }
      this.cardScroll = 0;
      this.optAt = 0;
   }

   private float searchBox(RefitScreen.Row var1, float var2, float var3, float var4) {
      String var5 = this.ui.body;
      float var6 = 28.0F;
      float var7 = Style.lineHeight(var5);
      String var8 = "AVAILABLE";
      float var9 = Style.width(var8, "graphics/fonts/orbitron12condensed.fnt") + 34.0F;
      float var10 = var2 + var4 - var9;
      float var11 = 14.0F;
      float var12 = var3 - (var6 + var11) / 2.0F;
      boolean var13 = LobbyScreen.inside(var10, var3 - var6, var9, var6);
      LobbyScreen.fill(var10, var12, var11, var11, this.availableOnly ? Style.alpha(CYAN, 70) : new Color(0, 0, 0, 90));
      LobbyScreen.outline(var10, var12, var11, var11, !this.availableOnly && !var13 ? LobbyScreen.LINE : CYAN);
      if (this.availableOnly) {
         this.ui.text("x", var5, Color.WHITE, var10 + 3.0F, var12 + var11 - (var11 - var7) / 2.0F + 1.0F, var11);
      }

      Style.text(
         var8,
         "graphics/fonts/orbitron12condensed.fnt",
         !this.availableOnly && !var13 ? Style.DIM : CYAN,
         var10 + var11 + 8.0F,
         var3 - (var6 - Style.lineHeight("graphics/fonts/orbitron12condensed.fnt")) / 2.0F,
         var9
      );
      this.hits.add(new RefitScreen.Hit(var10, var3 - var6, var9, var6, 4, 16, ""));
      var4 -= var9 + 10.0F;
      boolean var14 = LobbyScreen.inside(var2, var3 - var6, var4, var6);
      LobbyScreen.fill(var2, var3 - var6, var4, var6, this.typingSearch ? new Color(0, 0, 0, 120) : (var14 ? TILE_OVER : new Color(0, 0, 0, 80)));
      LobbyScreen.outline(var2, var3 - var6, var4, var6, this.typingSearch ? CYAN : LobbyScreen.LINE);
      Style.text(
         "SEARCH",
         "graphics/fonts/orbitron12condensed.fnt",
         !this.typingSearch && this.search.isEmpty() ? Style.FAINT : CYAN,
         var2 + 9.0F,
         var3 - (var6 - Style.lineHeight("graphics/fonts/orbitron12condensed.fnt")) / 2.0F,
         70.0F
      );
      String var15 = var1.kind == 5 ? "hull mods" : (var1.kind == 1 ? "fighter wings" : "weapons");
      boolean var16 = System.currentTimeMillis() / 400L % 2L == 0L;
      String var17 = this.search.isEmpty() && !this.typingSearch
         ? "Type to find " + var15 + " by name or tag, #tag for that tag only  (Ctrl+F)"
         : this.search + (this.typingSearch && var16 ? "_" : "");
      // one line: the hint is cut at its end, what is typed keeps its end in view
      if (this.search.isEmpty() && !this.typingSearch) {
         var17 = Widgets.fit(var17, var5, var4 - 110.0F);
      } else {
         while (var17.length() > 1 && Style.width(var17, var5) > var4 - 110.0F) {
            var17 = var17.substring(1);
         }
      }
      this.ui
         .text(var17, var5, this.search.isEmpty() && !this.typingSearch ? Style.FAINT : Panel.TEXT, var2 + 70.0F, var3 - (var6 - var7) / 2.0F, var4 - 110.0F);
      this.hits.add(new RefitScreen.Hit(var2, var3 - var6, var4, var6, 4, 13, ""));
      if (!this.search.isEmpty()) {
         float var18 = 26.0F;
         boolean var19 = LobbyScreen.inside(var2 + var4 - var18 - 2.0F, var3 - var6 + 2.0F, var18, var6 - 4.0F);
         this.ui.text("x", var5, var19 ? Color.WHITE : Panel.DIM, var2 + var4 - var18 + 7.0F, var3 - (var6 - var7) / 2.0F, var18);
         this.hits.add(new RefitScreen.Hit(var2 + var4 - var18 - 2.0F, var3 - var6 + 2.0F, var18, var6 - 4.0F, 4, 14, ""));
      }

      return var3 - var6;
   }

   private void bottomBar(RefitPlan var1, float var2, float var3, float var4, float var5) {
      boolean var6 = this.docked() && !var1.isEmpty() && var1.allProblems().isEmpty();
      int var7 = SavedRefits.count(this.data.memberId);
      float var8 = this.button(var2, var3, 190.0F, var5, "SEND TO HOST", var6 ? Panel.GOOD : Panel.DIM, true, 0) + 10.0F;
      var8 = this.button(var8, var3, 100.0F, var5, "SAVE", Style.ACCENT, true, 18) + 10.0F;
      var8 = this.button(var8, var3, 230.0F, var5, "SAVED REFITS (" + var7 + "/" + 3 + ")", this.savedView ? Color.WHITE : Style.ACCENT, true, 17) + 10.0F;
      var8 = this.button(var8, var3, 150.0F, var5, "START OVER", Panel.WARN, !var1.isEmpty() || !this.req.note.isEmpty(), 1) + 10.0F;
      var8 = this.button(var8, var3, 110.0F, var5, "BACK", Panel.TEXT, true, 2) + 16.0F;
      String var9 = !this.status.isEmpty()
         ? this.status.replace('\n', ' ')
         : (
            !this.docked()
               ? "Planning: your plan is kept. SAVE it, or send it once the host docks at a market."
               : (
                  var1.isEmpty()
                     ? "Change something, then send it. The host checks it and accepts or denies it; nothing changes until then."
                     : (
                        !var1.wanted.isEmpty()
                           ? "Some of it isn't to be had here: SAVE it for later, and put what's missing on your wish list."
                           : (!var1.allProblems().isEmpty() ? "Fix what is in red first." : "Ready to send.")
                     )
               )
         );
      this.ui
         .text(var9, this.ui.body, !this.status.isEmpty() ? this.statusColor : (var6 ? Panel.GOOD : Panel.DIM), var8, var3 + var5 - 6.0F, var2 + var4 - var8);
   }

   private void savedRefits(float var1, float var2, float var3, float var4) {
      float var5 = Style.section("Saved refits of this ship", var1, var2, var3) - 6.0F;
      var5 = this.ui
            .text(
               "Up to 3 per ship, kept on this PC. Loading one finds each item wherever the host can get it here.", this.ui.body, Panel.DIM, var1, var5, var3
            )
         - 10.0F;
      SimpleDateFormat var6 = new SimpleDateFormat("d MMM HH:mm");

      for (int var7 = 1; var7 <= 3; var7++) {
         float var8 = 104.0F;
         if (var5 - var8 < var4) {
            break;
         }

         SavedRefits.Saved var9 = SavedRefits.get(this.data.memberId, var7);
         LobbyScreen.fill(var1, var5 - var8, var3, var8, TILE);
         LobbyScreen.outline(var1, var5 - var8, var3, var8, LobbyScreen.LINE);
         float var10 = var5 - 8.0F;
         if (var9 == null) {
            var10 = this.ui.text("Refit " + var7 + ":  empty", this.ui.body, Panel.DIM, var1 + 10.0F, var10, var3 - 20.0F) - 4.0F;
         } else {
            RefitRequest var11 = this.forHere(var9.request);
            RefitPlan var12 = var11 == null ? null : this.plan(var11);
            int var13 = var9.request.changes.size()
               + var9.request.addMods.size()
               + var9.request.removeMods.size()
               + var9.request.buildIn.size()
               + (var9.request.vents != this.data.vents ? 1 : 0)
               + (var9.request.caps != this.data.caps ? 1 : 0);
            String var14 = "Refit "
               + var7
               + (var9.request.note.isEmpty() ? "" : ":  \"" + var9.request.note + "\"")
               + "   (saved "
               + var6.format(new Date(var9.at))
               + ")";
            var10 = this.ui.text(var14, this.ui.body, Panel.TEXT, var1 + 10.0F, var10, var3 - 20.0F) - 2.0F;
            String var15 = var13 + " change" + (var13 == 1 ? "" : "s");
            if (var12 != null) {
               var15 = var15 + (var12.wanted.isEmpty() ? ",  everything to be had here" : ",  " + var12.wantedCount() + " not to be had here");
            }

            if (var12 != null && var12.wanted.isEmpty() && !var12.allProblems().isEmpty()) {
               var15 = var15 + ",  " + var12.allProblems().size() + " other problem" + (var12.allProblems().size() == 1 ? "" : "s");
            }

            var10 = this.ui.text(var15, this.ui.body, var12 != null && !var12.wanted.isEmpty() ? Panel.WARN : Panel.DIM, var1 + 10.0F, var10, var3 - 20.0F)
               - 4.0F;
         }

         float var20 = var5 - var8 + 8.0F;
         float var21 = (var3 - 20.0F - 18.0F) / 4.0F;
         float var22 = var1 + 10.0F;
         var22 = this.button(var22, var20, var21, 28.0F, "SAVE HERE", Style.ACCENT, true, 100 + var7 * 10 + 0) + 6.0F;
         var22 = this.button(var22, var20, var21, 28.0F, "LOAD", Panel.GOOD, var9 != null, 100 + var7 * 10 + 1) + 6.0F;
         var22 = this.button(var22, var20, var21, 28.0F, "DELETE", Panel.BAD, var9 != null, 100 + var7 * 10 + 2) + 6.0F;
         this.button(var22, var20, var21, 28.0F, "WISH MISSING", Panel.WARN, var9 != null, 100 + var7 * 10 + 3);
         var5 -= var8 + 8.0F;
      }

      if (var5 - 34.0F >= var4) {
         this.button(var1, var5 - 30.0F, 120.0F, 30.0F, "CLOSE", Panel.DIM, true, 20);
      }
   }

    // ---- the loadout as planned, for weapon groups and stats ----

    /** Slot to weapon id ("" for an emptied one) for the slots that can be changed, as the plan leaves them. */
    private Map<String, String> plannedWeapons() {
        Map<String, String> m = new java.util.LinkedHashMap<String, String>();
        for (String s : data.fitSlots) m.put(s, data.weaponIn(s));
        for (RefitRequest.Change c : req.changes) if (!c.wing) m.put(c.place, c.item);
        for (RefitData.Loadout l : data.loadouts) { // a loadout picked: its weapons in the slots it owns
            int at = picked(l);
            if (at != l.current) for (String s : l.slots) m.put(s, l.weapon(at, s));
        }
        return m;
    }

    private List<String> plannedWings() {
        List<String> l = new ArrayList<String>(data.wings);
        for (RefitRequest.Change c : req.changes) {
            if (!c.wing) continue;
            try { int b = Integer.parseInt(c.place); if (b >= 0 && b < l.size()) l.set(b, c.item); } catch (NumberFormatException e) { /* none */ }
        }
        return l;
    }

    /** The weapon in a slot once the plan is done, built-in ones too, or null. */
    private String plannedWeaponIn(String slot, Map<String, String> planned, ShipHullSpecAPI hull) {
        String w = planned.get(slot);
        if (w == null) w = data.fixedWeapons.get(slot); // built in, as the host's ship has it
        if (w == null && hull != null) { try { w = hull.getBuiltInWeapons().get(slot); } catch (Throwable t) { /* none */ } }
        return w == null || w.isEmpty() ? null : w;
    }

    /** The slots whose weapon can go in a group once the plan is done: biggest first, as the game lists them. */
    private List<String> groupSlots() {
        List<String> out = new ArrayList<String>();
        ShipHullSpecAPI hull = hull();
        Map<String, String> planned = plannedWeapons();
        if (hull != null) {
            for (WeaponSlotAPI s : hull.getAllWeaponSlotsCopy()) {
                try {
                    if (FriendRefit.groupable(s) && plannedWeaponIn(s.getId(), planned, hull) != null) out.add(s.getId());
                } catch (Throwable t) { /* left out */ }
            }
        } else for (Map.Entry<String, String> e : planned.entrySet()) if (e.getValue() != null && !e.getValue().isEmpty()) out.add(e.getKey());
        final ShipHullSpecAPI h = hull;
        Collections.sort(out, new Comparator<String>() {
            public int compare(String a, String b) {
                int c = size(h, b) - size(h, a);
                return c != 0 ? c : a.compareTo(b);
            }
        });
        return out;
    }

    private static final int GROUPS_SHOWN = 7;

    /** The groups as they will be (the plan's, else the host's), seven of them, empty ones included. */
    private List<RefitData.Group> viewGroups() {
        List<RefitData.Group> out = new ArrayList<RefitData.Group>();
        List<RefitData.Group> src = req.groups != null ? req.groups : data.groups;
        if (src != null) for (RefitData.Group g : src) if (out.size() < GROUPS_SHOWN) out.add(g);
        while (out.size() < GROUPS_SHOWN) out.add(new RefitData.Group());
        return out;
    }

    /** The plan's own groups, made from the host's on the first change; null if the host can't take them. */
    private List<RefitData.Group> editGroups() {
        if (data.groups == null) { status = "The host's Wingman is older: weapon groups can't be sent to it."; statusColor = Panel.WARN; return null; }
        if (req.groups == null) {
            req.groups = new ArrayList<RefitData.Group>();
            for (RefitData.Group g : data.groups) if (req.groups.size() < GROUPS_SHOWN) req.groups.add(g.copy());
        }
        while (req.groups.size() < GROUPS_SHOWN) req.groups.add(new RefitData.Group());
        return req.groups;
    }

    /** Groups set back the way the host has them are no change. */
    private void tidyGroups() {
        if (req.groups != null && data.groups != null && RefitData.sameGroups(req.groups, data.groups)) req.groups = null;
    }

    /** Puts a slot's weapon in a group, or, if it is in that group already, in none (the game places it). */
    private void moveToGroup(String slot, int group) {
        List<RefitData.Group> gs = editGroups();
        if (gs == null || group < 0 || group >= gs.size()) return;
        boolean wasThere = gs.get(group).slots.contains(slot);
        for (RefitData.Group g : gs) g.slots.remove(slot);
        if (!wasThere) gs.get(group).slots.add(slot);
        tidyGroups();
    }

    /** The groups the game would make for the planned loadout. */
    private void autoArrange() {
        if (editGroups() == null) return;
        Map<String, String> planned = plannedWeapons();
        List<RefitData.Group> auto = LoadoutStats.autoGroups(data.hullId, planned);
        if (auto == null) { status = "The game's arrangement can't be worked out here."; statusColor = Panel.WARN; return; }
        req.groups = new ArrayList<RefitData.Group>();
        for (RefitData.Group g : auto) if (req.groups.size() < GROUPS_SHOWN) req.groups.add(g);
        while (req.groups.size() < GROUPS_SHOWN) req.groups.add(new RefitData.Group());
        tidyGroups();
    }

    // ---- stats: worked out again only when the loadout changes ----

    private String statsKey = "", beforeKey = "";
    private LoadoutStats.Values statsNow, statsBefore;

    private void workStats() {
        Map<String, String> planned = plannedWeapons();
        List<String> wings = plannedWings();
        List<String> mods = new ArrayList<String>(data.hullmods);
        mods.removeAll(req.removeMods);
        for (String id : req.addMods) if (!mods.contains(id)) mods.add(id);
        List<String> sMods = new ArrayList<String>(data.sMods);
        for (String id : req.buildIn) { mods.remove(id); if (!sMods.contains(id)) sMods.add(id); }
        String key = data.memberId + "|" + data.hullId + "|" + planned + "|" + wings + "|" + mods + "|" + sMods + "|" + data.permaMods + "|" + req.vents + "|" + req.caps;
        if (key.equals(statsKey) && statsNow != null) return;
        String was = data.memberId + "|" + data.hullId + "|" + data.fitSlots + data.fitWeapons + "|" + data.wings + "|" + data.hullmods + "|" + data.sMods + "|" + data.permaMods + "|" + data.vents + "|" + data.caps;
        if (statsBefore == null || !was.equals(beforeKey)) {
            Map<String, String> before = new java.util.LinkedHashMap<String, String>();
            for (String s : data.fitSlots) before.put(s, data.weaponIn(s));
            for (Map.Entry<String, String> e : data.fixedWeapons.entrySet()) if (!before.containsKey(e.getKey())) before.put(e.getKey(), e.getValue());
            statsBefore = LoadoutStats.of(data.hullId, before, data.wings, data.hullmods, data.sMods, data.permaMods, data.vents, data.caps);
            beforeKey = was;
        }
        Map<String, String> withFixed = new java.util.LinkedHashMap<String, String>(planned);
        for (Map.Entry<String, String> e : data.fixedWeapons.entrySet()) if (!withFixed.containsKey(e.getKey())) withFixed.put(e.getKey(), e.getValue());
        statsNow = LoadoutStats.of(data.hullId, withFixed, wings, mods, sMods, data.permaMods, req.vents, req.caps);
        statsKey = key;
        // the same, for the pop-ups over hull mods and skills (what each changes on this ship), with the officer's skills
        ShipEffects.Ship e = new ShipEffects.Ship();
        e.hullId = data.hullId;
        e.hullSize = data.hullSize;
        e.weapons.putAll(withFixed);
        e.wings.addAll(wings);
        e.mods.addAll(mods);
        e.sMods.addAll(sMods);
        e.perma.addAll(data.permaMods);
        e.vents = req.vents;
        e.caps = req.caps;
        if (shipFor != null && shipFor.id.equals(data.memberId)) {
            for (String sk : shipFor.skills) {
                int c = sk.lastIndexOf(':');
                int level = 1;
                try { level = Integer.parseInt(sk.substring(c + 1)); } catch (Throwable t) { /* 1 */ }
                e.skills.put(c < 0 ? sk : sk.substring(0, c), level);
            }
        }
        effectsShip = e;
    }

    /** This ship as the pop-ups see it (see workStats), and the lobby's card of it (for its officer's skills). */
    private ShipEffects.Ship effectsShip;
    private Roster.Member shipFor;


    /** The loadout's numbers, two to a line, each with how much the plan changes it. */
    private float stats(float x, float top, float w) {
        try { workStats(); } catch (Throwable t) { return top; }
        LoadoutStats.Values a = statsNow, b = statsBefore;
        if (a == null) return top;
        float bal0 = a.dissipation - a.weaponFlux;
        float y = foldHead("l:stats", "Stats", "flux " + (bal0 >= 0 ? "+" : "") + Math.round(bal0) + "/s" + (a.full ? "" : ",  hull mods not counted"), x, top, w) - 2f;
        if (isFolded("l:stats")) return y - 6f;
        List<Object[]> cells = new ArrayList<Object[]>();
        cells.add(stat("Flux capacity", a.capacity, b == null ? a.capacity : b.capacity, 1, 0));
        cells.add(stat("Dissipation", a.dissipation, b == null ? a.dissipation : b.dissipation, 1, 0));
        cells.add(stat("Weapon flux/s", a.weaponFlux, b == null ? a.weaponFlux : b.weaponFlux, -1, 0));
        float bal = a.dissipation - a.weaponFlux, balWas = b == null ? bal : b.dissipation - b.weaponFlux;
        Object[] balance = stat("Flux balance", bal, balWas, 1, 0);
        if (bal < 0f) balance[3] = Panel.BAD;
        cells.add(balance);
        switch (a.defense) {
            case FRONT:
            case OMNI:
                cells.add(new Object[] { "Shield", (a.defense == com.fs.starfarer.api.combat.ShieldAPI.ShieldType.OMNI ? "omni " : "front ") + Math.round(a.shieldArc), "", Panel.TEXT });
                cells.add(stat("Shield upkeep/s", a.shieldUpkeep, b == null ? a.shieldUpkeep : b.shieldUpkeep, -1, 0));
                cells.add(stat("Shield flux/dmg", a.shieldEfficiency, b == null ? a.shieldEfficiency : b.shieldEfficiency, -1, 2));
                break;
            case PHASE:
                cells.add(stat("Phase cost", a.phaseCost, b == null ? a.phaseCost : b.phaseCost, -1, 0));
                cells.add(stat("Phase upkeep/s", a.phaseUpkeep, b == null ? a.phaseUpkeep : b.phaseUpkeep, -1, 0));
                break;
            default:
                cells.add(new Object[] { "Shield", "none", "", Panel.DIM });
        }
        cells.add(stat("Weapon DPS", a.dps, b == null ? a.dps : b.dps, 1, 0));
        cells.add(stat("Hull", a.hull, b == null ? a.hull : b.hull, 1, 0));
        cells.add(stat("Armor", a.armor, b == null ? a.armor : b.armor, 1, 0));
        cells.add(stat("Top speed", a.speed, b == null ? a.speed : b.speed, 1, 0));
        String body = ui.body;
        float colGap = 14f, cw = (w - colGap) / 2f, lh = Style.lineHeight(body) + 2f;
        for (int i = 0; i < cells.size(); i++) {
            Object[] c = cells.get(i);
            float cx = x + (i % 2) * (cw + colGap), cy = y - (i / 2) * lh;
            String value = (String) c[1], delta = (String) c[2];
            float vw = Style.width(value, body), dw = delta.isEmpty() ? 0f : Style.width(delta, Style.SMALL_FONT) + 4f;
            line((String) c[0], body, Panel.DIM, cx, cy, Math.max(20f, cw - vw - dw - 6f));
            Style.textRight(value, body, (Color) c[3], cx + cw - dw, cy);
            if (!delta.isEmpty()) Style.textRight(delta, Style.SMALL_FONT, (Color) c[4], cx + cw, cy + 1f);
        }
        y -= ((cells.size() + 1) / 2) * lh + 2f;
        return line("Before officer and host skills", Style.SMALL_FONT, Style.FAINT, x, y, w);
    }

    /** A stat: its name, value, change from now ("" if none), the value's color and the change's (better green, worse red). */
    private static Object[] stat(String name, float now, float was, int better, int decimals) {
        String v = decimals == 0 ? grouped(Math.round(now)) : String.valueOf(Math.round(now * 100f) / 100f);
        float d = now - was;
        boolean same = decimals == 0 ? Math.round(now) == Math.round(was) : Math.abs(d) < 0.005f;
        String delta = same ? "" : (d > 0 ? "+" : "-") + (decimals == 0 ? grouped(Math.round(Math.abs(d))) : String.valueOf(Math.round(Math.abs(d) * 100f) / 100f));
        Color dc = same ? Panel.DIM : (d > 0) == (better > 0) ? Panel.GOOD : Panel.BAD;
        return new Object[] { name, v, delta, same ? Panel.TEXT : dc, dc };
    }

    /**
     * The weapon groups: a line for each weapon with a box for each group (click one to put the weapon there, or
     * again to leave it to the game), and over them each group's fire mode and autofire.
     */
    private void groupsPanel(RefitPlan plan, FriendRefit.Names names, float x, float top, float w, float floor) {
        String body = ui.body;
        float y = Style.section("Weapon groups", x, top, w) - 4f;
        if (data.groups == null) {
            Style.callout("The host's Wingman is an older version that doesn't send weapon groups. Once the host updates, they can be set here.", Panel.WARN, x, y, w);
            return;
        }
        boolean narrow = w < 520f; // (a short screen's column: shorter words on the buttons)
        float bx = button(x, y - 30f, narrow ? 120f : 170f, 30f, narrow ? "ARRANGE" : "AUTO-ARRANGE", CYAN, true, B_ARRANGE) + 8f;
        boolean groupsChanged = changed(new Row(GROUPS, ""));
        if (groupsChanged) bx = button(bx, y - 30f, 90f, 30f, "UNDO", Panel.WARN, true, B_UNDO) + 8f;
        String setLabel = "SET GROUPS NOW";
        if (data.liveGroups) { // the host sets them at once, apart from the rest of the plan
            float sw = Math.max(110f, x + w - bx);
            if (sw < 200f) setLabel = "SET NOW";
            button(x + w - sw, y - 30f, sw, 30f, setLabel, Panel.GOOD, groupsChanged, B_GROUPS_NOW);
        }
        y -= 42f;
        List<RefitData.Group> gs = viewGroups();
        float cell = 36f, cg = 4f, gridW = GROUPS_SHOWN * cell + (GROUPS_SHOWN - 1) * cg;
        float nameW = Math.max(60f, w - gridW - 10f), gx = x + w - gridW;
        float lh = Style.lineHeight(body), rowH = Math.max(24f, lh + 8f);
        // the head: group numbers, fire mode, autofire
        line("Group", body, Panel.DIM, x, y - (rowH - lh) / 2f, nameW);
        for (int g = 0; g < GROUPS_SHOWN; g++) {
            float cx = gx + g * (cell + cg);
            String n = String.valueOf(g + 1);
            ui.text(n, body, gs.get(g).slots.isEmpty() ? Style.FAINT : CYAN, cx + (cell - Style.width(n, body)) / 2f, y - (rowH - lh) / 2f, cell + 20f);
        }
        y -= rowH;
        line("Fire mode", body, Panel.DIM, x, y - (rowH - lh) / 2f, nameW);
        for (int g = 0; g < GROUPS_SHOWN; g++) {
            float cx = gx + g * (cell + cg);
            boolean alt = gs.get(g).alternating, over = LobbyScreen.inside(cx, y - rowH + 2f, cell, rowH - 4f);
            LobbyScreen.fill(cx, y - rowH + 2f, cell, rowH - 4f, over ? TILE_OVER : TILE);
            LobbyScreen.outline(cx, y - rowH + 2f, cell, rowH - 4f, over ? CYAN : LobbyScreen.LINE);
            String t = alt ? "ALT" : "LNK";
            ui.text(t, body, alt ? Panel.WARN : Panel.TEXT, cx + (cell - Style.width(t, body)) / 2f, y - (rowH - lh) / 2f, cell + 20f);
            hits.add(new Hit(cx, y - rowH + 2f, cell, rowH - 4f, H_GMODE, g, ""));
        }
        y -= rowH;
        line("Autofire", body, Panel.DIM, x, y - (rowH - lh) / 2f, nameW);
        for (int g = 0; g < GROUPS_SHOWN; g++) {
            float cx = gx + g * (cell + cg);
            boolean on = gs.get(g).autofire, over = LobbyScreen.inside(cx, y - rowH + 2f, cell, rowH - 4f);
            LobbyScreen.fill(cx, y - rowH + 2f, cell, rowH - 4f, on ? Style.alpha(Panel.GOOD, 50) : over ? TILE_OVER : TILE);
            LobbyScreen.outline(cx, y - rowH + 2f, cell, rowH - 4f, over ? CYAN : on ? Panel.GOOD : LobbyScreen.LINE);
            String t = on ? "ON" : "off";
            ui.text(t, body, on ? Panel.GOOD : Style.FAINT, cx + (cell - Style.width(t, body)) / 2f, y - (rowH - lh) / 2f, cell + 20f);
            hits.add(new Hit(cx, y - rowH + 2f, cell, rowH - 4f, H_GAUTO, g, ""));
        }
        y -= rowH + 4f;
        LobbyScreen.fill(x, y, w, 1f, Style.RULE);
        y -= 6f;
        // the weapons
        List<String> slots = groupSlots();
        Map<String, String> planned = plannedWeapons();
        ShipHullSpecAPI hull = hull();
        String note = (data.liveGroups ? setLabel + " puts them on the ship at once (no market or yes needed); weapons your plan adds are grouped when the refit is done. " : "")
                + "Click a box to put a weapon in that group; click it again to leave the weapon to the game, which places any weapon in no group when the refit is done."
                + " LNK fires the group's weapons together, ALT one after another.";
        float noteH = Style.height(note, body, w) + lh + 12f;
        float listFloor = floor + noteH;
        int fit = Math.max(1, (int) ((y - listFloor) / rowH));
        groupScroll = Math.max(0, Math.min(groupScroll, Math.max(0, slots.size() - fit)));
        groupArea = new float[] { x, listFloor, w, y - listFloor };
        if (slots.isEmpty()) y = ui.text("No weapons fitted.", body, Panel.DIM, x, y, w) - 6f;
        LoadoutStats.Values st = statsNow;
        for (int i = groupScroll; i < slots.size() && i < groupScroll + fit; i++) {
            String slot = slots.get(i);
            String wpn = plannedWeaponIn(slot, planned, hull);
            String key = RefitData.key(RefitData.WEAPON, wpn);
            WeaponSlotAPI ws = slotOf(slot);
            boolean over = LobbyScreen.inside(x, y - rowH, nameW, rowH);
            if (over) {
                LobbyScreen.fill(x, y - rowH + 1f, nameW, rowH - 2f, TILE_OVER);
                Integer op = data.opCosts.get(key);
                Tips.hover(key, false, data.hullSize, op == null ? -1 : op);
            }
            LobbyScreen.fill(x + 3f, y - rowH / 2f - 3f, 6f, 6f, typeColor(ws));
            boolean builtIn = (ws != null && ws.isBuiltIn()) || data.fixedWeapons.containsKey(slot);
            float[] fd = st == null ? null : st.perSlot.get(slot);
            String extra = fd == null ? "" : (fd[1] >= 0.5f ? "   " + Math.round(fd[1]) + " dps" : "") + (fd[0] >= 0.5f ? "   " + Math.round(fd[0]) + " flux/s" : "");
            line(names.item(key).replace(" LPC", "") + (builtIn ? " (built in)" : "") + extra, body, builtIn ? Panel.DIM : Panel.TEXT, x + 14f, y - (rowH - lh) / 2f, nameW - 16f);
            int in = -1;
            for (int g = 0; g < gs.size(); g++) if (gs.get(g).slots.contains(slot)) { in = g; break; }
            for (int g = 0; g < GROUPS_SHOWN; g++) {
                float cx = gx + g * (cell + cg);
                boolean on = g == in, o = LobbyScreen.inside(cx, y - rowH + 2f, cell, rowH - 4f);
                LobbyScreen.fill(cx, y - rowH + 2f, cell, rowH - 4f, on ? TILE_MARKED : o ? TILE_OVER : TILE);
                LobbyScreen.outline(cx, y - rowH + 2f, cell, rowH - 4f, on ? CYAN : o ? CYAN : LobbyScreen.LINE);
                if (on) { String n = String.valueOf(g + 1); ui.text(n, body, Color.WHITE, cx + (cell - Style.width(n, body)) / 2f, y - (rowH - lh) / 2f, cell + 20f); }
                hits.add(new Hit(cx, y - rowH + 2f, cell, rowH - 4f, H_GCELL, g, slot));
            }
            y -= rowH;
        }
        if (slots.size() > fit) line((groupScroll + 1) + "-" + Math.min(slots.size(), groupScroll + fit) + " of " + slots.size() + " weapons (wheel to scroll)", body, Panel.DIM, x, listFloor - 4f, w);
        ui.text(note, body, Style.FAINT, x, floor + Style.height(note, body, w) + 2f, w);
    }


    /** A weapon's range, damage and flux per second, or a wing's craft and refit time, for its card. */
    private static String quickStats(String key) {
        try {
            String id = key.substring(2);
            if (key.startsWith("f:")) {
                com.fs.starfarer.api.loading.FighterWingSpecAPI f = Global.getSettings().getFighterWingSpec(id);
                return f.getNumFighters() + " craft   refit " + Math.round(f.getRefitTime()) + " s" + (f.getRoleDesc() == null || f.getRoleDesc().isEmpty() ? "" : "   " + f.getRoleDesc());
            }
            WeaponSpecAPI w = Global.getSettings().getWeaponSpec(id);
            com.fs.starfarer.api.combat.WeaponAPI.DerivedWeaponStatsAPI d = w.getDerivedStats();
            // most wanted first: what is cut to fit the card is the end
            StringBuilder sb = new StringBuilder();
            if (d != null) {
                float dps = d.getSustainedDps() > 0f ? d.getSustainedDps() : d.getDps();
                if (!w.isNoDPSInTooltip() && dps > 0f) sb.append(Math.round(dps)).append(" dps   ");
                if (d.getFluxPerSecond() > 0f) sb.append(Math.round(d.getFluxPerSecond())).append(" flux/s   ");
            }
            sb.append(Math.round(w.getMaxRange())).append(" range");
            if (w.getDamageType() != null) {
                switch (w.getDamageType()) {
                    case HIGH_EXPLOSIVE: sb.append("   HE"); break;
                    case KINETIC: sb.append("   kinetic"); break;
                    case FRAGMENTATION: sb.append("   frag"); break;
                    case ENERGY: sb.append("   energy"); break;
                    default: break;
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }


    private static final Map<String, String> fitted = new java.util.HashMap<String, String>();

    /** The text cut to one line of that width, with "..." when it was cut (kept, worked out once). */
    static String fit(String s, String font, float w) {
        if (s == null || s.isEmpty()) return "";
        String key = font + "|" + Math.round(w) + "|" + s;
        String done = fitted.get(key);
        if (done != null) return done;
        if (fitted.size() > 2000) fitted.clear();
        com.fs.starfarer.api.ui.LabelAPI m = Style.label("Ag", font, Panel.TEXT, 4000f);
        String out = s;
        if (m.computeTextWidth(s) > w) {
            int lo = 0, hi = s.length();
            while (lo < hi) { // the longest start that fits with the dots
                int mid = (lo + hi + 1) / 2;
                if (m.computeTextWidth(s.substring(0, mid).trim() + "...") <= w) lo = mid; else hi = mid - 1;
            }
            out = s.substring(0, lo).trim() + "...";
        }
        fitted.put(key, out);
        return out;
    }

    /** One line of text, cut to fit. */
    private float line(String s, String font, Color c, float x, float top, float w) {
        return ui.text(fit(s, font, w), font, c, x, top, w + 40f);
    }


   private static String grouped(long var0) {
      String var2 = String.valueOf(Math.abs(var0));
      StringBuilder var3 = new StringBuilder();

      for (int var4 = 0; var4 < var2.length(); var4++) {
         if (var4 > 0 && (var2.length() - var4) % 3 == 0) {
            var3.append(',');
         }

         var3.append(var2.charAt(var4));
      }

      return (var0 < 0L ? "-" : "") + var3;
   }

   private static final class Hit {
      final float x;
      final float y;
      final float w;
      final float h;
      final int type;
      final int index;
      final String id;

      Hit(float var1, float var2, float var3, float var4, int var5, int var6, String var7) {
         this.x = var1;
         this.y = var2;
         this.w = var3;
         this.h = var4;
         this.type = var5;
         this.index = var6;
         this.id = var7;
      }

      boolean has(float var1, float var2) {
         return var1 >= this.x && var1 <= this.x + this.w && var2 >= this.y && var2 <= this.y + this.h;
      }
   }

   private static final class Option {
      final String key;
      final String from;
      final int count;
      final float price;
      final boolean usable;
      boolean elsewhere;
      String name;

      Option(String var1, String var2, int var3, float var4, boolean var5) {
         this.key = var1;
         this.from = var2;
         this.count = var3;
         this.price = var4;
         this.usable = var5;
      }
   }

   private static final class Row {
      final int kind;
      final String id;

      Row(int var1, String var2) {
         this.kind = var1;
         this.id = var2;
      }
   }
}
