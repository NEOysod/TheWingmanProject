package wingman;

import com.fs.starfarer.api.Global;

/**
 * Copying text for the player to paste elsewhere (a join code, into Discord). The game itself only reads the
 * clipboard (LWJGL's Sys.getClipboard); writing goes through Java's own (AWT, which the game's launcher uses too).
 * If that is refused, the text is written to saves/common/wingman_code.txt instead, to open and copy from.
 */
final class Clip {
    private Clip() {}

    static final String FILE = "wingman_code.txt";

    /** Copies the text. Returns null if it is on the clipboard, otherwise where it was put instead. */
    static String copy(String text) {
        try {
            java.awt.datatransfer.StringSelection s = new java.awt.datatransfer.StringSelection(text);
            java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(s, null);
            return null;
        } catch (Throwable t) {
            Global.getLogger(Clip.class).info("Wingman: the clipboard can't be written here (" + t.getClass().getSimpleName() + "); the code goes to saves/common/" + FILE);
        }
        try {
            Global.getSettings().writeTextFileToCommon(FILE, text);
            return "saves/common/" + FILE;
        } catch (Throwable t) {
            return "nowhere (copy it from the screen)";
        }
    }

    /** What is on the clipboard, or "" (the game's own way of reading it). */
    static String paste() {
        try {
            String s = org.lwjgl.Sys.getClipboard();
            return s == null ? "" : s.trim();
        } catch (Throwable t) {
            return "";
        }
    }
}
