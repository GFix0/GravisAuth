package mod.gfix.dev.gravis.social;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Persistent teams. The file is small and hand-editable; every change
 * rewrites it through a temporary file so a crash mid-save cannot leave
 * a half-written team list behind.
 *
 * <p>Teams survive restarts and logouts. A team disappears when its last
 * member leaves, or when the owner runs {@code /team delete}.
 */
public final class Teams {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private static final Path FILE = FabricLoader.getInstance()
            .getConfigDir()
            .resolve("gravis-teams.json");

    private static final long INVITE_TTL_MS = TimeUnit.MINUTES.toMillis(5);

    private static final int NAME_MIN = 2;
    private static final int NAME_MAX = 24;
    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9_-]+");

    /** Keyed by the lowercased name, so "Builders" and "builders" collide. */
    private static final Map<String, Team> BY_NAME = new LinkedHashMap<>();
    private static final Map<UUID, Team> BY_MEMBER = new LinkedHashMap<>();

    /** The self-test must not touch the real file on a live server. */
    private static boolean testMode = false;

    private Teams() {
    }

    public static void initialize() {
        load();
    }

    private static void load() {
        BY_NAME.clear();
        BY_MEMBER.clear();

        if (testMode || !Files.isRegularFile(FILE)) {
            return;
        }

        try (Reader reader = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
            StoredFile stored = GSON.fromJson(reader, StoredFile.class);

            if (stored == null || stored.teams == null) {
                return;
            }

            for (StoredTeam entry : stored.teams) {
                if (entry == null || entry.name == null || entry.owner == null) {
                    continue;
                }

                UUID owner;

                try {
                    owner = UUID.fromString(entry.owner);
                } catch (IllegalArgumentException exception) {
                    continue;
                }

                String ownerName = entry.members != null
                        ? entry.members.getOrDefault(entry.owner, "?")
                        : "?";
                Team team = new Team(entry.name, owner, ownerName);

                if (entry.members != null) {
                    for (Map.Entry<String, String> member : entry.members.entrySet()) {
                        try {
                            team.addMember(UUID.fromString(member.getKey()), member.getValue());
                        } catch (IllegalArgumentException ignored) {
                            // A hand-edited file should not stop the server.
                        }
                    }
                }

                if (team.members().isEmpty()) {
                    continue;
                }

                BY_NAME.put(entry.name.toLowerCase(Locale.ROOT), team);

                for (UUID member : team.members().keySet()) {
                    BY_MEMBER.put(member, team);
                }
            }

            Gravis.LOGGER.info("Loaded {} team(s) from {}", BY_NAME.size(), FILE);
        } catch (Exception exception) {
            Gravis.LOGGER.error("Cannot read {}", FILE, exception);
        }
    }

    private static void save() {
        if (testMode) {
            return;
        }

        StoredFile stored = new StoredFile();

        for (Team team : BY_NAME.values()) {
            StoredTeam entry = new StoredTeam();
            entry.name = team.name();
            entry.owner = team.owner().toString();
            entry.members = new LinkedHashMap<>();

            for (Map.Entry<UUID, String> member : team.members().entrySet()) {
                entry.members.put(member.getKey().toString(), member.getValue());
            }

            stored.teams.add(entry);
        }

        try {
            Files.createDirectories(FILE.getParent());
            Path temporary = FILE.resolveSibling(FILE.getFileName() + ".tmp");

            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                GSON.toJson(stored, writer);
                writer.write("\n");
            }

            Files.move(
                    temporary,
                    FILE,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
            );
        } catch (Exception exception) {
            Gravis.LOGGER.error("Cannot write {}", FILE, exception);
        }
    }

    public static Team teamOf(UUID uuid) {
        return BY_MEMBER.get(uuid);
    }

    public static Team byName(String name) {
        return name == null ? null : BY_NAME.get(name.toLowerCase(Locale.ROOT));
    }

    public static Result create(
            MinecraftServer server,
            Member player,
            String name
    ) {
        if (BY_MEMBER.containsKey(player.uuid())) {
            return Result.error("You are already in a team. Leave it first.");
        }

        String invalid = validateName(name);

        if (invalid != null) {
            return Result.error(invalid);
        }

        if (BY_NAME.containsKey(name.toLowerCase(Locale.ROOT))) {
            return Result.error("A team named " + name + " already exists.");
        }

        Team team = new Team(name, player.uuid(), player.name());
        BY_NAME.put(name.toLowerCase(Locale.ROOT), team);
        BY_MEMBER.put(player.uuid(), team);
        save();
        TeamGlow.sync(server, team);

        return Result.ok("Team " + name + " created. Invite players with /team invite <player>.");
    }

    public static Result invite(Member inviter, Member target) {
        Team team = BY_MEMBER.get(inviter.uuid());

        if (team == null) {
            return Result.error("You are not in a team. Create one with /team create <name>.");
        }

        if (team.isMember(target.uuid())) {
            return Result.error(target.name() + " is already in your team.");
        }

        if (BY_MEMBER.containsKey(target.uuid())) {
            return Result.error(target.name() + " is already in another team.");
        }

        long now = System.currentTimeMillis();
        team.pruneInvites(now);
        team.invite(target.uuid(), now + INVITE_TTL_MS);

        return Result.ok("Invited " + target.name() + " to team " + team.name() + ".");
    }

    public static Result accept(MinecraftServer server, Member player, String teamName) {
        if (BY_MEMBER.containsKey(player.uuid())) {
            return Result.error("You are already in a team. Leave it first.");
        }

        long now = System.currentTimeMillis();
        Team team;

        if (teamName != null) {
            team = byName(teamName);

            if (team == null) {
                return Result.error("No team named " + teamName + ".");
            }

            team.pruneInvites(now);

            if (!team.hasInvite(player.uuid(), now)) {
                return Result.error("You have no pending invite to team " + team.name() + ".");
            }
        } else {
            List<Team> invited = invitedTeams(player.uuid(), now);

            if (invited.isEmpty()) {
                return Result.error("You have no pending team invites.");
            }

            if (invited.size() > 1) {
                return Result.error("You have several invites (" + names(invited)
                        + "). Use /team accept <team>.");
            }

            team = invited.get(0);
        }

        team.clearInvite(player.uuid());
        team.addMember(player.uuid(), player.name());
        BY_MEMBER.put(player.uuid(), team);
        save();

        broadcast(server, team, player.uuid(), player.name()
                + " joined team " + team.name() + ".");

        TeamGlow.sync(server, team);

        return Result.ok("You joined team " + team.name() + ".");
    }

    public static Result decline(Member player, String teamName) {
        long now = System.currentTimeMillis();
        Team team;

        if (teamName != null) {
            team = byName(teamName);

            if (team == null) {
                return Result.error("No team named " + teamName + ".");
            }

            team.pruneInvites(now);

            if (!team.hasInvite(player.uuid(), now)) {
                return Result.error("You have no pending invite to team " + team.name() + ".");
            }
        } else {
            List<Team> invited = invitedTeams(player.uuid(), now);

            if (invited.isEmpty()) {
                return Result.error("You have no pending team invites.");
            }

            if (invited.size() > 1) {
                return Result.error("You have several invites (" + names(invited)
                        + "). Use /team decline <team>.");
            }

            team = invited.get(0);
        }

        team.clearInvite(player.uuid());

        return Result.ok("Declined the invite to team " + team.name() + ".");
    }

    public static Result leave(MinecraftServer server, Member player) {
        Team team = BY_MEMBER.get(player.uuid());

        if (team == null) {
            return Result.error("You are not in a team.");
        }

        boolean wasOwner = team.isOwner(player.uuid());

        team.removeMember(player.uuid());
        BY_MEMBER.remove(player.uuid());

        // The leaver stops glowing teammates immediately; the rest get the
        // updated roster below.
        TeamGlow.clear(server, List.of(player.uuid()));

        if (team.members().isEmpty()) {
            BY_NAME.remove(team.name().toLowerCase(Locale.ROOT));
            save();
            return Result.ok("You left team " + team.name()
                    + ". The team was deleted because it had no members.");
        }

        if (wasOwner) {
            UUID next = team.members().keySet().iterator().next();
            team.setOwner(next);
            save();
            broadcast(server, team, player.uuid(), player.name() + " left team "
                    + team.name() + ". Ownership passed to " + memberName(team, next) + ".");
            TeamGlow.sync(server, team);
            return Result.ok("You left team " + team.name() + ".");
        }

        save();
        broadcast(server, team, player.uuid(), player.name() + " left team " + team.name() + ".");
        TeamGlow.sync(server, team);
        return Result.ok("You left team " + team.name() + ".");
    }

    public static Result rename(MinecraftServer server, Member player, String newName) {
        Team team = BY_MEMBER.get(player.uuid());

        if (team == null) {
            return Result.error("You are not in a team.");
        }

        if (!team.isOwner(player.uuid())) {
            return Result.error("Only the owner can rename the team.");
        }

        String invalid = validateName(newName);

        if (invalid != null) {
            return Result.error(invalid);
        }

        String key = newName.toLowerCase(Locale.ROOT);
        Team existing = BY_NAME.get(key);

        if (existing != null && existing != team) {
            return Result.error("A team named " + newName + " already exists.");
        }

        String oldName = team.name();
        BY_NAME.remove(oldName.toLowerCase(Locale.ROOT));
        team.rename(newName);
        BY_NAME.put(key, team);
        save();

        broadcast(server, team, player.uuid(), "Team " + oldName
                + " was renamed to " + newName + ".");

        return Result.ok("Team " + oldName + " renamed to " + newName + ".");
    }

    public static Result delete(MinecraftServer server, Member player) {
        Team team = BY_MEMBER.get(player.uuid());

        if (team == null) {
            return Result.error("You are not in a team.");
        }

        if (!team.isOwner(player.uuid())) {
            return Result.error("Only the owner can delete the team.");
        }

        String name = team.name();
        List<UUID> former = new ArrayList<>(team.members().keySet());

        for (UUID member : former) {
            BY_MEMBER.remove(member);
        }

        BY_NAME.remove(name.toLowerCase(Locale.ROOT));
        save();

        broadcast(server, team, player.uuid(), "Team " + name
                + " was deleted by " + player.name() + ".");

        TeamGlow.clear(server, former);

        return Result.ok("Team " + name + " deleted.");
    }

    public static Result info(Member player) {
        Team team = BY_MEMBER.get(player.uuid());

        if (team == null) {
            return Result.error("You are not in a team.");
        }

        StringBuilder builder = new StringBuilder();
        builder.append("Team ").append(team.name())
                .append(" (owner: ").append(memberName(team, team.owner())).append(")\n");

        for (Map.Entry<UUID, String> member : team.members().entrySet()) {
            builder.append("- ").append(member.getValue());

            if (member.getKey().equals(team.owner())) {
                builder.append(" (owner)");
            }

            builder.append('\n');
        }

        return Result.ok(builder.toString().stripTrailing());
    }

    public static List<String> pendingInvites(UUID uuid) {
        long now = System.currentTimeMillis();
        List<String> names = new ArrayList<>();

        for (Team team : BY_NAME.values()) {
            team.pruneInvites(now);

            if (team.hasInvite(uuid, now)) {
                names.add(team.name());
            }
        }

        return names;
    }

    /** Test hook: work in memory only and start from an empty map. */
    public static void beginTest() {
        testMode = true;
        BY_NAME.clear();
        BY_MEMBER.clear();
    }

    /** Test hook: drop the test data and reload the real file. */
    public static void endTest() {
        testMode = false;
        load();
    }

    private static List<Team> invitedTeams(UUID uuid, long now) {
        List<Team> invited = new ArrayList<>();

        for (Team team : BY_NAME.values()) {
            team.pruneInvites(now);

            if (team.hasInvite(uuid, now)) {
                invited.add(team);
            }
        }

        return invited;
    }

    private static String names(List<Team> teams) {
        List<String> names = new ArrayList<>(teams.size());

        for (Team team : teams) {
            names.add(team.name());
        }

        return String.join(", ", names);
    }

    private static void broadcast(
            MinecraftServer server,
            Team team,
            UUID except,
            String message
    ) {
        if (server == null) {
            return;
        }

        Text text = Text.literal(message);

        for (UUID member : team.members().keySet()) {
            if (member.equals(except)) {
                continue;
            }

            ServerPlayerEntity online = server.getPlayerManager().getPlayer(member);

            if (online != null) {
                online.sendMessage(text);
            }
        }
    }

    private static String memberName(Team team, UUID uuid) {
        return team.members().getOrDefault(uuid, "?");
    }

    private static String validateName(String name) {
        if (name == null || name.isEmpty()) {
            return "Team name is missing.";
        }

        if (name.length() < NAME_MIN || name.length() > NAME_MAX) {
            return "Team name must be " + NAME_MIN + "-" + NAME_MAX + " characters long.";
        }

        if (!NAME_PATTERN.matcher(name).matches()) {
            return "Team name may contain letters, digits, _ and - only.";
        }

        return null;
    }

    private static final class StoredFile {
        List<StoredTeam> teams = new ArrayList<>();
    }

    private static final class StoredTeam {
        String name;
        String owner;
        Map<String, String> members = new LinkedHashMap<>();
    }
}
