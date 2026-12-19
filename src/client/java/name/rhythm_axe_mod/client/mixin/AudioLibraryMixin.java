package name.rhythm_axe_mod.client.mixin;

import com.mojang.blaze3d.audio.Library;
import name.rhythm_axe_mod.client.RhythmAxeMusic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Library.class)
public abstract class AudioLibraryMixin {
    @Inject(method = "cleanup()V", at = @At("HEAD"))
    private void rhythmAxe$beforeAudioCleanup(CallbackInfo ci) {
        RhythmAxeMusic.onAudioCleanup();
    }
}
