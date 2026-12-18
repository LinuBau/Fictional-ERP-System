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
 * Employee/Admin workflow: creates a new track in music.tracks (allowing 0+ stock) and logs CREATE audit.
 */
public final class CreateTrackWorkflow implements Workflow<TrackPayload, Track> {

    private static final WorkflowSpec SPEC =
            WorkflowSpec.authenticatedWrite("music.track.create", Set.of(Role.EMPLOYEE, Role.ADMIN));

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<Track> outputType() {
        return Track.class;
    }

    @Override
    public Track execute(WorkflowContext ctx, TxContext tx, TrackPayload input) throws SQLException {
        TrackMapper.validatePayload(input);
        String mbid = TrackMapper.normalizeNullableMbid(input.mbid());

        String sql = """
                INSERT INTO music.tracks (
                    mbid, artist, album, song_title, genre, shelf_cd, shelf_vinyl,
                    cd_list_price, vinyl_list_price, mp3_list_price,
                    cd_cost_price, vinyl_cost_price, mp3_cost_price,
                    cd_stock, vinyl_stock, mp3_available
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING\s""" + TrackMapper.SELECT_COLUMNS;

        Track created;
        try (PreparedStatement ps = tx.conn().prepareStatement(sql)) {
            ps.setString(1, mbid);
            ps.setString(2, TrackMapper.nonNullTrim(input.artist()));
            ps.setString(3, TrackMapper.nonNullTrim(input.album()));
            ps.setString(4, TrackMapper.nonNullTrim(input.songTitle()));
            ps.setString(5, TrackMapper.nonNullTrim(input.genre()));
            ps.setString(6, TrackMapper.nonNullTrim(input.shelfCd()));
            ps.setString(7, TrackMapper.nonNullTrim(input.shelfVinyl()));
            ps.setBigDecimal(8, input.cdListPrice());
            ps.setBigDecimal(9, input.vinylListPrice());
            ps.setBigDecimal(10, input.mp3ListPrice());
            ps.setBigDecimal(11, input.cdCostPrice());
            ps.setBigDecimal(12, input.vinylCostPrice());
            ps.setBigDecimal(13, input.mp3CostPrice());
            ps.setInt(14, input.cdStock());
            ps.setInt(15, input.vinylStock());
            ps.setBoolean(16, input.mp3Available());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                created = TrackMapper.fromResultSet(rs);
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new DomainException(new DomainError.Conflict("error.music.duplicate_mbid"));
            }
            throw e;
        }

        tx.recordAudit("music.tracks", String.valueOf(created.id()), AuditAction.CREATE, null, created);
        return created;
    }
}
