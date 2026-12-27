package name.rhythm_axe_mod;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

/** 管理员判定：命令权限等级 ≥ ADMINS（3）。单人开作弊的存档主为 OWNERS（4），同样视为管理员。 */
public final class AdminCheck {
    private AdminCheck() {
    }

    public static boolean isAdmin(ServerPlayer player) {
        return player != null && player.permissions().hasPermission(Permissions.COMMANDS_ADMIN);
    }
}
