@import erp.fw.auth.SessionInfoWorkflow.SessionView
@import erp.fw.web.I18n
@import erp.pilot.music.model.Track

@param SessionView session
@param Track track
@param String errorMessage = null

@template.layout(
    pageTitle = I18n.t(session.locale(), "music.action.edit") + " #" + track.id(),
    locale = session.locale(),
    session = session,
    errorMessage = errorMessage,
    content = @`
        <section class="card">
            <h1>${I18n.t(session.locale(), "music.action.edit")}: ${track.songTitle()} (#${track.id()})</h1>
            <form method="POST" action="/music/tracks/${track.id()}" class="stack-form">
                <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                <input type="hidden" name="version" value="${track.version()}">
                <div class="filter-grid">
                    <div class="form-field"><label>MBID</label><input name="mbid" type="text" value="${track.mbid() != null ? track.mbid() : ""}"></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.artist")}</label><input name="artist" type="text" value="${track.artist()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.album")}</label><input name="album" type="text" value="${track.album()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.title")}</label><input name="songTitle" type="text" value="${track.songTitle()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.genre")}</label><input name="genre" type="text" value="${track.genre()}"></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.shelf_cd")}</label><input name="shelfCd" type="text" value="${track.shelfCd()}"></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.shelf_vinyl")}</label><input name="shelfVinyl" type="text" value="${track.shelfVinyl()}"></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.cd_price")}</label><input name="cdListPrice" type="number" step="0.01" min="0" value="${track.cdListPrice()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.vinyl_price")}</label><input name="vinylListPrice" type="number" step="0.01" min="0" value="${track.vinylListPrice()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.mp3_price")}</label><input name="mp3ListPrice" type="number" step="0.01" min="0" value="${track.mp3ListPrice()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.cd_cost")}</label><input name="cdCostPrice" type="number" step="0.01" min="0" value="${track.cdCostPrice()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.vinyl_cost")}</label><input name="vinylCostPrice" type="number" step="0.01" min="0" value="${track.vinylCostPrice()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.mp3_cost")}</label><input name="mp3CostPrice" type="number" step="0.01" min="0" value="${track.mp3CostPrice()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.cd_stock")}</label><input name="cdStock" type="number" min="0" value="${track.cdStock()}" required></div>
                    <div class="form-field"><label>${I18n.t(session.locale(), "music.col.vinyl_stock")}</label><input name="vinylStock" type="number" min="0" value="${track.vinylStock()}" required></div>
                    <div class="form-field"><label><input name="mp3Available" type="checkbox" value="1" checked="${track.mp3Available()}"> ${I18n.t(session.locale(), "music.col.mp3")}</label></div>
                </div>
                <div class="inline-form">
                    <button type="submit" class="btn btn-primary">${I18n.t(session.locale(), "music.action.save")}</button>
                    <a href="/music/catalog" class="btn btn-secondary">${I18n.t(session.locale(), "music.invoice.back_catalog")}</a>
                </div>
            </form>
        </section>
    `
)
