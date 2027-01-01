package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.executeAll;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;
import static atlas.adapters.Sql.uuid;

import atlas.ingestion.BatchValidator;
import atlas.ingestion.Independence;
import atlas.ingestion.Independence.Fact;
import atlas.ingestion.Independence.Grounds;
import atlas.ingestion.Independence.Level;
import atlas.ingestion.Independence.Registered;
import atlas.ingestion.RunManifest;
import atlas.ingestion.SourceDeclaration;
import atlas.ingestion.SourceFile;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** SQL for registered sources and for what the checks of a run rest on. Callers own the transaction. */
public final class SourceStore {
  public record Version(long id, String sha256, String declaredBy) {}

  /** The latest version of a source. The confirmation is null if nobody has confirmed this version. */
  public record Latest(SourceDeclaration declaration, String declaredBy, @Nullable String confirmedBy,
      @Nullable String evidence, @Nullable LocalDate confirmedUntil) {}

  /** What a check rested on when the run was calculated, and what it rests on now if that is something else. */
  public record Strength(Grounds then, @Nullable Grounds now) {}

  private SourceStore() {}

  public static Optional<UUID> organisation(Connection c, String name) throws SQLException {
    return one(c, "select id from organisation where name = ?", r -> uuid(r, "id"), name);
  }

  public static Optional<Version> version(Connection c, UUID organisation, String source, String version)
      throws SQLException {
    return one(c, """
        select v.id, v.sha256, v.declared_by from source_version v join source s on s.id = v.source_id
        where s.organisation_id = ? and lower(s.name) = lower(?) and v.version = ?""",
        r -> new Version(r.getLong("id"), r.getString("sha256"), r.getString("declared_by")),
        organisation, source, version);
  }

  public static void insert(Connection c, UUID organisation, SourceDeclaration declaration, SourceFile file,
      String declaredBy) throws SQLException {
    RunStore.storeFiles(c, organisation, file, Map.of());
    execute(c, "insert into source (organisation_id, name) values (?, ?) on conflict do nothing", organisation,
        declaration.name());
    execute(c, """
        insert into source_version (organisation_id, source_id, version, sha256, declared_by)
        select organisation_id, id, ?, ?, ? from source where organisation_id = ? and lower(name) = lower(?)""",
        declaration.version(), file.sha256(), declaredBy, organisation, declaration.name());
  }

  public static void confirm(Connection c, UUID organisation, Version version, String confirmedBy, String evidence,
      LocalDate until) throws SQLException {
    execute(c, "insert into source_confirmation (organisation_id, source_version_id, declared_by, confirmed_by, evidence, "
        + "valid_until) values (?, ?, ?, ?, ?, ?)", organisation, version.id(), version.declaredBy(), confirmedBy,
        evidence, until);
  }

  public static List<Latest> latest(Connection c, UUID organisation) throws SQLException {
    return many(c, """
        select f.content, v.declared_by, k.confirmed_by, k.evidence, k.valid_until
        from source s
        join lateral (select * from source_version where source_id = s.id order by id desc limit 1) v on true
        join source_file f on f.organisation_id = v.organisation_id and f.sha256 = v.sha256
        left join lateral (select * from source_confirmation where source_version_id = v.id
          order by id desc limit 1) k on true
        where s.organisation_id = ? order by lower(s.name)""",
        r -> new Latest(SourceDeclaration.read(r.getBytes("content")), r.getString("declared_by"),
            r.getString("confirmed_by"), r.getString("evidence"), r.getObject("valid_until", LocalDate.class)),
        organisation);
  }

  private static List<Grounds> judge(Connection c, UUID organisation, RunManifest set) throws SQLException {
    Map<String, Registered> sources = new HashMap<>();
    for (Latest l : latest(c, organisation)) {
      sources.put(Independence.key(l.declaration().name()), new Registered(l.declaration(), l.confirmedUntil()));
    }
    return Independence.of(set, sources, LocalDate.now(ZoneOffset.UTC));
  }

  /** Keeps what the checks of a run rest on at this moment. */
  public static void record(Connection c, UUID organisation, UUID runId, RunManifest set) throws SQLException {
    executeAll(c, "insert into run_independence (organisation_id, run_id, fact, level, reason) values (?, ?, ?, ?, ?)",
        judge(c, organisation, set).stream()
            .map(g -> new Object[] {organisation, runId, g.fact().name(), g.level().name(), g.reason()}).toList());
  }

  /** Empty for a run without figures and for one from before sources could be registered. */
  public static List<Strength> strengths(Connection c, UUID runId) throws SQLException {
    Map<Fact, Grounds> stored = many(c, "select fact, level, reason from run_independence where run_id = ?",
        r -> new Grounds(Fact.valueOf(r.getString("fact")), Level.valueOf(r.getString("level")), r.getString("reason")),
        runId).stream().collect(Collectors.toMap(Grounds::fact, Function.identity()));
    if (stored.isEmpty()) {
      return List.of();
    }
    UUID organisation = one(c, "select organisation_id from run where id = ?", r -> uuid(r, "organisation_id"), runId)
        .orElseThrow();
    List<Strength> all = new ArrayList<>();
    for (Grounds now : judge(c, organisation, manifest(c, runId))) {
      Grounds then = stored.get(now.fact());
      all.add(new Strength(then, now.level() == then.level() ? null : now));
    }
    return all;
  }

  /** What a run was told about its files. */
  public static RunManifest manifest(Connection c, UUID runId) throws SQLException {
    return BatchValidator.manifest(one(c, """
        select f.sha256, f.content from run r
        join source_file f on f.organisation_id = r.organisation_id and f.sha256 = r.manifest_sha256 where r.id = ?""",
        r -> new SourceFile(r.getBytes("content"), r.getString("sha256")), runId).orElseThrow(), false);
  }
}
