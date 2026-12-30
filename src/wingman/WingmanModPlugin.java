package wingman;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;

import wingman.net.HostSession;

/**
 * Campaign side of hosting: once the host is back on the campaign map, the battle is certainly over, however it
 * ended, so joiners are told to leave it; and the pre-battle lobby (CampaignLobby). Both are "transient": never
 * written into a save, so the mod can be added to or removed from a campaign freely.
 */
public class WingmanModPlugin extends BaseModPlugin {
    @Override
    public void onApplicationLoad() {
        // Which build this is, beyond the version: playtest zips of the same version differ.
        Global.getLogger(WingmanModPlugin.class).info("Wingman: build " + Build.ID);
        wingman.net.Msg.ownBuild = Build.ID;
        Global.getLogger(WingmanModPlugin.class).info(AgentGate.startupLine());
    }

    @Override
    public void onGameLoad(boolean newGame) {
        if (MapCopy.isCopy()) { // a joiner's copy of the host's campaign: nothing of ours that hosts or changes a campaign
            try { MapScreen.install(); }
            catch (Throwable t) { throw new IllegalStateException("Wingman: the host's map can't be watched over, so it isn't opened", t); }
            return;
        }
        MapHost.over("The host loaded another save.");
        FriendRefit.forgetCampaign("The host loaded another save.");
        ObjectiveMirror.restore(); // a campaign's battles get every objective's own script
        try {
            Global.getSector().addTransientScript(new Watch());
            Global.getSector().addTransientScript(new CampaignLobby());
            CampaignSettings.install(); // Ctrl+Shift+O on the campaign map
            OfficerLinkPanel.install(); // Ctrl+Shift+L: officers linked to friends
            CampaignPlayerList.install(); // who is connected, top right of the campaign map
            FriendRefitPanel.install(); // friends' refits waiting for the host (Ctrl+Shift+R)
            WishListPanel.install(); // friends' wish lists, for the host to buy at markets
            WishList.install();
        } catch (Throwable t) {
            Global.getLogger(WingmanModPlugin.class).warn("Wingman: could not watch the campaign for battles ending; "
                    + "joiners may have to leave a finished battle themselves", t);
        }
    }

    /** A copy of the host's campaign is never saved, whoever asks (see MapCopy). */
    @Override
    public void beforeGameSave() { MapCopy.guardSave(); }

    static final class Watch implements EveryFrameScript {
        private long lastLook;
        private boolean broken;

        public boolean isDone() { return false; }
        public boolean runWhilePaused() { return true; }

        public void advance(float amount) {
            if (broken) return;
            long now = System.currentTimeMillis();
            if (now - lastLook < 1000) return;
            lastLook = now;
            try {
                if (Global.getCurrentState() == GameState.CAMPAIGN) HostSession.endBattleIfOpen();
            } catch (Throwable t) {
                broken = true;
                Global.getLogger(WingmanModPlugin.class).warn("Wingman: campaign watch stopped", t);
            }
        }
    }
}
