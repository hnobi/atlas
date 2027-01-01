package atlas.adapters;

import static atlas.adapters.Sql.execute;
import static atlas.adapters.Sql.executeAll;
import static atlas.adapters.Sql.many;
import static atlas.adapters.Sql.one;

import atlas.domain.Securities;
import atlas.domain.Security;
import atlas.domain.Security.AssetClass;
import atlas.domain.Security.Identifier;
import atlas.domain.Security.Listing;
import atlas.domain.Security.Name;
import atlas.domain.Security.Scheme;
import atlas.ingestion.Role;
import atlas.integration.Reading;
import atlas.integration.Reading.Unresolved;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** SQL for instruments, and for what the reading of an export found or missed among them. */
public final class InstrumentStore {
  /** One version. Nobody has confirmed it if the confirmation is null. */
  public record Entry(Securities.Version version, String proposedBy, Instant proposedAt,
      @Nullable Confirmation confirmation) {}

  public record Confirmation(long id, String by, String evidence, Instant at) {}

  /** A name that an export in an open session has and Atlas did not find. */
  public record Waiting(Name name, LocalDate day, LocalDate session, Role role, String file) {}

  private InstrumentStore() {}

  /** Every version of every instrument, or only of the one with this code. By code and with the latest first. */
  public static List<Entry> all(Connection c, UUID organisation, @Nullable String code) throws SQLException {
    String from = " from instrument_version v join instrument i on i.id = v.instrument_id ";
    String where = " where v.organisation_id = ? and (?::text is null or lower(i.code) = lower(?)) ";
    Map<Long, List<Listing>> listings = new HashMap<>();
    many(c, "select l.*" + from + "join listing l on l.instrument_version_id = v.id" + where
        + "order by l.is_primary desc, l.venue",
        r -> listings.computeIfAbsent(r.getLong("instrument_version_id"), k -> new ArrayList<>()).add(new Listing(
            r.getString("venue"), r.getString("currency"), r.getString("price_unit"), r.getBoolean("is_primary"))),
        organisation, code, code);
    Map<Long, List<Identifier>> identifiers = new HashMap<>();
    many(c, "select n.*" + from + "join identifier n on n.instrument_version_id = v.id" + where + "order by n.position",
        r -> identifiers.computeIfAbsent(r.getLong("instrument_version_id"), k -> new ArrayList<>()).add(new Identifier(
            name(r), r.getObject("valid_from", LocalDate.class), r.getObject("valid_to", LocalDate.class))),
        organisation, code, code);
    return many(c, "select v.*, i.code, k.id as confirmation, k.confirmed_by, k.evidence, k.confirmed_at" + from
        + "left join instrument_confirmation k on k.instrument_version_id = v.id" + where
        + "order by lower(i.code), v.version desc", r -> {
          long id = r.getLong("id");
          return new Entry(new Securities.Version(id, r.getInt("version"), new Security(r.getString("code"),
              r.getString("name"), AssetClass.valueOf(r.getString("asset_class")), r.getString("issuer"),
              r.getString("country"), listings.get(id), identifiers.get(id))), r.getString("proposed_by"),
              instant(r, "proposed_at"), r.getString("confirmed_by") == null ? null : new Confirmation(
                  r.getLong("confirmation"), r.getString("confirmed_by"), r.getString("evidence"), instant(r, "confirmed_at")));
        }, organisation, code, code);
  }

  /** The last confirmation there is, or 0. */
  public static long latestConfirmation(Connection c, UUID organisation) throws SQLException {
    return one(c, "select coalesce(max(id), 0) as id from instrument_confirmation where organisation_id = ?",
        r -> r.getLong("id"), organisation).orElseThrow();
  }

  /** The latest confirmed version of each instrument as it was after this confirmation. */
  public static Securities confirmed(Connection c, UUID organisation, long asOf) throws SQLException {
    Map<String, Securities.Version> latest = new HashMap<>();
    for (Entry e : all(c, organisation, null)) {
      if (e.confirmation() != null && e.confirmation().id() <= asOf) {
        latest.putIfAbsent(e.version().security().id(), e.version());
      }
    }
    return new Securities(List.copyOf(latest.values()));
  }

  /** Two people may propose or confirm at once. The second waits, and then sees what the first did. */
  public static void lock(Connection c, UUID organisation) throws SQLException {
    one(c, "select pg_advisory_xact_lock(hashtextextended('instrument ' || ?, 0))", r -> true, organisation.toString());
  }

  public static int proposedSince(Connection c, UUID organisation, String person, Instant since) throws SQLException {
    return one(c, "select count(*) as n from instrument_version where organisation_id = ? and proposed_by = ? "
        + "and proposed_at > ?", r -> r.getInt("n"), organisation, person, since.atOffset(ZoneOffset.UTC)).orElseThrow();
  }

  public static void propose(Connection c, UUID organisation, Security s, int version, String person)
      throws SQLException {
    execute(c, "insert into instrument (organisation_id, code) values (?, ?) on conflict do nothing", organisation, s.id());
    long id = one(c, """
        insert into instrument_version (organisation_id, instrument_id, version, name, asset_class, issuer, country,
          proposed_by)
        select organisation_id, id, ?, ?, ?, ?, ?, ? from instrument where organisation_id = ? and code = ?
        returning id""", r -> r.getLong("id"), version, s.name(), s.assetClass().name(), s.issuer(), s.country(),
        person, organisation, s.id()).orElseThrow();
    executeAll(c, "insert into listing (organisation_id, instrument_version_id, venue, currency, price_unit, is_primary) "
        + "values (?, ?, ?, ?, ?, ?)", s.listings().stream().map(l -> new Object[] {
          organisation, id, l.venue(), l.currency(), l.priceUnit(), l.primary()}).toList());
    List<Object[]> names = new ArrayList<>();
    for (Identifier i : s.identifiers()) {
      names.add(new Object[] {organisation, id, names.size(), i.name().scheme().name(), i.name().value(),
          i.name().venue(), i.name().source(), i.validFrom(), i.validTo()});
    }
    executeAll(c, "insert into identifier (organisation_id, instrument_version_id, position, scheme, value, venue, source, "
        + "valid_from, valid_to) values (?, ?, ?, ?, ?, ?, ?, ?, ?)", names);
  }

  public static void confirm(Connection c, UUID organisation, Entry entry, String person, String evidence)
      throws SQLException {
    execute(c, "insert into instrument_confirmation (organisation_id, instrument_version_id, proposed_by, confirmed_by, "
        + "evidence) values (?, ?, ?, ?, ?)", organisation, entry.version().key(), entry.proposedBy(), person, evidence);
  }

  static void record(Connection c, UUID organisation, long lineage, Reading reading) throws SQLException {
    executeAll(c, "insert into lineage_instrument (organisation_id, lineage_id, instrument_version_id) values (?, ?, ?)",
        reading.instruments().stream().map(v -> new Object[] {organisation, lineage, v.key()}).toList());
    List<Object[]> missed = new ArrayList<>();
    for (Unresolved u : reading.unresolved()) {
      missed.add(new Object[] {organisation, lineage, missed.size(), u.row(), u.name().scheme().name(),
          u.name().value(), u.name().venue(), u.name().source(), u.day(), u.several()});
    }
    executeAll(c, "insert into lineage_unresolved (organisation_id, lineage_id, position, row_number, scheme, value, "
        + "venue, source, day, several) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", missed);
  }

  /** What the latest readings of the files in the open sessions of a book could not find. */
  public static List<Waiting> waiting(Connection c, UUID bookId) throws SQLException {
    return many(c, """
        select distinct n.scheme, n.value, n.venue, n.source, n.day, w.closing_session, u.role, f.name as file
        from workspace w
        join raw_file_use u on u.workspace_id = w.id and u.removed_at is null
        join raw_file f on f.id = u.raw_file_id
        join lineage l on l.id = (select max(x.id) from lineage x where x.raw_file_id = f.id)
        join lineage_unresolved n on n.lineage_id = l.id
        where w.book_id = ? and w.manifest_id is null
        order by w.closing_session, n.scheme, n.value, n.day, f.name""",
        r -> new Waiting(name(r), r.getObject("day", LocalDate.class), r.getObject("closing_session", LocalDate.class),
            Role.valueOf(r.getString("role")), r.getString("file")), bookId);
  }

  private static Name name(ResultSet r) throws SQLException {
    return new Name(Scheme.valueOf(r.getString("scheme")), r.getString("value"), r.getString("venue"),
        r.getString("source"));
  }

  private static Instant instant(ResultSet r, String column) throws SQLException {
    return r.getObject(column, OffsetDateTime.class).toInstant();
  }
}
