package erp.pilot.music.workflows;

import erp.fw.audit.AuditAction;
import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;
import erp.pilot.music.model.Track;
import erp.pilot.music.workflows.TrackMapper.TrackPayload;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

/**
 * Employee/Admin workflow: updates a track with Layer 4 optimistic versioning (WHERE id=? AND version=?)
 * and records a single atomic JSONB UPDATE audit snapshot.
 */
public final class UpdateTrackWorkflow implements Workflow<UpdateTrackWorkflow.Input, Track> {

    private static final WorkflowSpec SPEC =
            WorkflowSpec.authenticatedWrite("music.track.update", Set.of(Role.EMPLOYEE, Role.ADMIN));

    public record Input(long trackId, int expectedVersion, TrackPayload payload) {
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<Track> outputType() {
        return Track.class;
    }

    @Override
    public Track execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        if (input == null || input.trackId() < 1) {
            throw new DomainException(new DomainError.NotFound("music.tracks", "invalid"));
        }
        TrackMapper.validatePayload(input.payload());
        TrackPayload p = input.payload();

        Track before;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT " + TrackMapper.SELECT_COLUMNS + " FROM music.tracks WHERE id = ? FOR UPDATE")) {
            ps.setLong(1, input.trackId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new DomainException(new DomainError.NotFound("music.tracks", String.valueOf(input.trackId())));
                }
                before = TrackMapper.fromResultSet(rs);
            }
        }

        if (before.version() != input.expectedVersion()) {
            throw new DomainException(new DomainError.Conflict("error.tx.contention"));
        }

        String sql = """
                UPDATE music.tracks
                SET mbid = ?, artist = ?, album = ?, song_title = ?, genre = ?,
                    shelf_cd = ?, shelf_vinyl = ?,
                    cd_list_price = ?, vinyl_list_price = ?, mp3_list_price = ?,
                    cd_cost_price = ?, vinyl_cost_price = ?, mp3_cost_price = ?,
                    cd_stock = ?, vinyl_stock = ?, mp3_available = ?,
                    version = version + 1, updated_at = NOW()
                WHERE id = ? AND version = ?
                RETURNING\s""" + TrackMapper.SELECT_COLUMNS;

        Track after;
        try (PreparedStatement ps = tx.conn().prepareStatement(sql)) {
            ps.setString(1, TrackMapper.normalizeNullableMbid(p.mbid()));
            ps.setString(2, TrackMapper.nonNullTrim(p.artist()));
            ps.setString(3, TrackMapper.nonNullTrim(p.album()));
            ps.setString(4, TrackMapper.nonNullTrim(p.songTitle()));
            ps.setString(5, TrackMapper.nonNullTrim(p.genre()));
            ps.setString(6, TrackMapper.nonNullTrim(p.shelfCd()));
            ps.setString(7, TrackMapper.nonNullTrim(p.shelfVinyl()));
            ps.setBigDecimal(8, p.cdListPrice());
            ps.setBigDecimal(9, p.vinylListPrice());
            ps.setBigDecimal(10, p.mp3ListPrice());
            ps.setBigDecimal(11, p.cdCostPrice());
            ps.setBigDecimal(12, p.vinylCostPrice());
            ps.setBigDecimal(13, p.mp3CostPrice());
            ps.setInt(14, p.cdStock());
            ps.setInt(15, p.vinylStock());
            ps.setBoolean(16, p.mp3Available());
            ps.setLong(17, input.trackId());
            ps.setInt(18, input.expectedVersion());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new DomainException(new DomainError.Conflict("error.tx.contention"));
                }
                after = TrackMapper.fromResultSet(rs);
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new DomainException(new DomainError.Conflict("error.music.duplicate_mbid"));
            }
            throw e;
        }

        tx.recordAudit("music.tracks", String.valueOf(after.id()), AuditAction.UPDATE, before, after);
        return after;
    }
}
