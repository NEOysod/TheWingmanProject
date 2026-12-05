package testmod;

import java.util.List;

import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin;
import com.fs.starfarer.api.input.InputEventAPI;

/** A mod's battle script that fails on a joiner's copy (as a weapon mod's asking a copy's gun for a barrel it lacks). */
public class BadScript extends BaseEveryFrameCombatPlugin {
    public int ran;
    @Override
    public void advance(float amount, List<InputEventAPI> events) {
        ran++;
        throw new IndexOutOfBoundsException("Index 1 out of bounds for length 1");
    }
}
