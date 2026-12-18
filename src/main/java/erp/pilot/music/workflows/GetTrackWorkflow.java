package erp.pilot.music.workflows;

import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;
import erp.pilot.music.model.Track;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

/**
 * Read-only workflow fetching a single track by ID.
 */
public final class GetTrackWorkflow implements Workflow<Long, Track> {

    private static final WorkflowSpec SPEC = WorkflowSpec.authenticatedRead("music.track.get", Set.of());

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<Track> outputType() {
        return Track.class;
    }

    @Override
    public Track execute(WorkflowContext ctx, TxContext tx, Long trackId) throws SQLException {
        if (trackId == null || trackId < 1) {
            throw new DomainException(new DomainError.NotFound("music.tracks", String.valueOf(trackId)));
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT " + TrackMapper.SELECT_COLUMNS + " FROM music.tracks WHERE id = ?")) {
            ps.setLong(1, trackId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new DomainException(new DomainError.NotFound("music.tracks", String.valueOf(trackId)));
                }
                return TrackMapper.fromResultSet(rs);
            }
        }
    }
}
