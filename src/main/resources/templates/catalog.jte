@import erp.fw.auth.SessionInfoWorkflow.SessionView
@import erp.fw.web.I18n
@import erp.pilot.music.model.CatalogModels.CatalogPage
@import erp.pilot.music.model.CatalogModels.TrackFilter
@import erp.pilot.music.model.Track

@param SessionView session
@param CatalogPage catalog
@param TrackFilter filter
@param String flashMessage = null
@param String errorMessage = null

@template.layout(
    pageTitle = I18n.t(session.locale(), "music.catalog.title"),
    locale = session.locale(),
    session = session,
    flashMessage = flashMessage,
    errorMessage = errorMessage,
    content = @`
        <section class="card">
            <h1>${I18n.t(session.locale(), "music.catalog.title")} (${catalog.totalHits()} ${I18n.t(session.locale(), "music.filter.hits")})</h1>
            <form method="GET" action="/music/catalog" class="stack-form">
                <input type="hidden" name="filtered" value="1">
                <div class="filter-grid">
                    <div class="form-field">
                        <label for="f-title">${I18n.t(session.locale(), "music.filter.title")}</label>
                        <input id="f-title" name="title" type="text" list="titles-list" value="${filter.title() != null ? filter.title() : ""}">
                        <datalist id="titles-list">
                            @for(String t : catalog.distinctTitles())
                                <option value="${t}"></option>
                            @endfor
                        </datalist>
                    </div>
                    <div class="form-field">
                        <label for="f-artist">${I18n.t(session.locale(), "music.filter.artist")}</label>
                        <input id="f-artist" name="artist" type="text" list="artists-list" value="${filter.artist() != null ? filter.artist() : ""}">
                        <datalist id="artists-list">
                            @for(String a : catalog.distinctArtists())
                                <option value="${a}"></option>
                            @endfor
                        </datalist>
                    </div>
                    <div class="form-field">
                        <label for="f-album">${I18n.t(session.locale(), "music.filter.album")}</label>
                        <input id="f-album" name="album" type="text" list="albums-list" value="${filter.album() != null ? filter.album() : ""}">
                        <datalist id="albums-list">
                            @for(String al : catalog.distinctAlbums())
                                <option value="${al}"></option>
                            @endfor
                        </datalist>
                    </div>
                    <div class="form-field">
                        <label for="f-genre">${I18n.t(session.locale(), "music.filter.genre")}</label>
                        <select id="f-genre" name="genre">
                            <option value="">${I18n.t(session.locale(), "music.filter.all_genres")}</option>
                            @for(String g : catalog.distinctGenres())
                                <option value="${g}" selected="${g.equals(filter.genre())}">${g}</option>
                            @endfor
                        </select>
                    </div>
                    <div class="form-field">
                        <label for="f-min">${I18n.t(session.locale(), "music.filter.min_price")}</label>
                        <input id="f-min" name="minPrice" type="number" step="0.01" min="0" value="${filter.minPrice() != null ? filter.minPrice().toPlainString() : ""}">
                    </div>
                    <div class="form-field">
                        <label for="f-max">${I18n.t(session.locale(), "music.filter.max_price")}</label>
                        <input id="f-max" name="maxPrice" type="number" step="0.01" min="0" value="${filter.maxPrice() != null ? filter.maxPrice().toPlainString() : ""}">
                    </div>
                </div>
                <div class="checkbox-row">
                    <label><input type="checkbox" name="cd" value="1" checked="${filter.includeCd()}"> CD</label>
                    <label><input type="checkbox" name="vinyl" value="1" checked="${filter.includeVinyl()}"> Vinyl</label>
                    <label><input type="checkbox" name="mp3" value="1" checked="${filter.includeMp3()}"> MP3</label>
                    <button type="submit" class="btn btn-primary btn-sm">${I18n.t(session.locale(), "music.filter.submit")}</button>
                    <a href="/music/catalog" class="btn btn-secondary btn-sm">${I18n.t(session.locale(), "music.filter.reset")}</a>
                </div>
            </form>
        </section>

        @if(session.isEmployeeOrAdmin())
            <section class="card" id="employee-catalog-tools">
                <details>
                    <summary><strong>${I18n.t(session.locale(), "music.action.create_track")}</strong></summary>
                    <form method="POST" action="/music/tracks" class="stack-form" style="margin-top:1rem;">
                        <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                        <div class="filter-grid">
                            <div class="form-field"><label>MBID</label><input name="mbid" type="text"></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.artist")}</label><input name="artist" type="text" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.album")}</label><input name="album" type="text" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.title")}</label><input name="songTitle" type="text" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.genre")}</label><input name="genre" type="text"></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.shelf_cd")}</label><input name="shelfCd" type="text"></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.shelf_vinyl")}</label><input name="shelfVinyl" type="text"></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.cd_price")}</label><input name="cdListPrice" type="number" step="0.01" min="0" value="9.99" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.vinyl_price")}</label><input name="vinylListPrice" type="number" step="0.01" min="0" value="19.99" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.mp3_price")}</label><input name="mp3ListPrice" type="number" step="0.01" min="0" value="0.99" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.cd_cost")}</label><input name="cdCostPrice" type="number" step="0.01" min="0" value="5.00" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.vinyl_cost")}</label><input name="vinylCostPrice" type="number" step="0.01" min="0" value="12.00" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.mp3_cost")}</label><input name="mp3CostPrice" type="number" step="0.01" min="0" value="0.50" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.cd_stock")}</label><input name="cdStock" type="number" min="0" value="10" required></div>
                            <div class="form-field"><label>${I18n.t(session.locale(), "music.col.vinyl_stock")}</label><input name="vinylStock" type="number" min="0" value="10" required></div>
                            <div class="form-field"><label><input name="mp3Available" type="checkbox" value="1" checked> ${I18n.t(session.locale(), "music.col.mp3")}</label></div>
                        </div>
                        <button type="submit" class="btn btn-primary btn-sm">${I18n.t(session.locale(), "music.action.save")}</button>
                    </form>
                </details>
                <details style="margin-top:0.75rem;">
                    <summary><strong>${I18n.t(session.locale(), "music.action.import_csv")}</strong></summary>
                    <form method="POST" action="/music/import" enctype="multipart/form-data" class="inline-form" style="margin-top:0.75rem;">
                        <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                        <input type="file" name="csvFile" accept=".csv,text/csv" required>
                        <button type="submit" class="btn btn-secondary btn-sm">${I18n.t(session.locale(), "music.action.import_submit")}</button>
                    </form>
                </details>
            </section>
        @endif

        <section class="card table-wrap">
            <table class="data-table" id="catalog-table">
                <thead>
                <tr>
                    @if(session.isEmployeeOrAdmin())
                        <th>${I18n.t(session.locale(), "music.col.id")}</th>
                    @endif
                    <th>${I18n.t(session.locale(), "music.col.title")}</th>
                    <th>${I18n.t(session.locale(), "music.col.artist")}</th>
                    <th>${I18n.t(session.locale(), "music.col.album")}</th>
                    <th>${I18n.t(session.locale(), "music.col.genre")}</th>
                    <th>${I18n.t(session.locale(), "music.col.cd_price")}</th>
                    <th>${I18n.t(session.locale(), "music.col.vinyl_price")}</th>
                    <th>${I18n.t(session.locale(), "music.col.mp3_price")}</th>
                    <th>${I18n.t(session.locale(), "music.col.cd_stock")}</th>
                    <th>${I18n.t(session.locale(), "music.col.vinyl_stock")}</th>
                    @if(session.isEmployeeOrAdmin())
                        <th>${I18n.t(session.locale(), "music.col.shelf_cd")}</th>
                        <th>${I18n.t(session.locale(), "music.col.shelf_vinyl")}</th>
                        <th>${I18n.t(session.locale(), "music.col.cd_cost")}</th>
                        <th>${I18n.t(session.locale(), "music.col.vinyl_cost")}</th>
                        <th>${I18n.t(session.locale(), "music.col.mp3_cost")}</th>
                    @endif
                    <th>${I18n.t(session.locale(), "music.col.actions")}</th>
                </tr>
                </thead>
                <tbody>
                @for(Track track : catalog.tracks())
                    <tr>
                        @if(session.isEmployeeOrAdmin())
                            <td>${track.id()}</td>
                        @endif
                        <td>${track.songTitle()}</td>
                        <td>${track.artist()}</td>
                        <td>${track.album()}</td>
                        <td>${track.genre()}</td>
                        <td>${track.cdListPrice()} €</td>
                        <td>${track.vinylListPrice()} €</td>
                        <td>${track.mp3Available() ? track.mp3ListPrice() + " €" : "-"}</td>
                        <td>${track.cdStock()}</td>
                        <td>${track.vinylStock()}</td>
                        @if(session.isEmployeeOrAdmin())
                            <td>${track.shelfCd()}</td>
                            <td>${track.shelfVinyl()}</td>
                            <td>${track.cdCostPrice()} €</td>
                            <td>${track.vinylCostPrice()} €</td>
                            <td>${track.mp3CostPrice()} €</td>
                        @endif
                        <td>
                            <a href="${track.youtubeSearchUrl()}" target="_blank" rel="noopener noreferrer" class="btn btn-ghost btn-sm">${I18n.t(session.locale(), "music.action.listen")}</a>
                            @if(session.isEmployeeOrAdmin())
                                <a href="/music/tracks/${track.id()}/edit" class="btn btn-secondary btn-sm">${I18n.t(session.locale(), "music.action.edit")}</a>
                                <form method="POST" action="/music/tracks/${track.id()}/delete" class="inline-form">
                                    <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                                    <button type="submit" class="btn btn-danger btn-sm">${I18n.t(session.locale(), "music.action.delete")}</button>
                                </form>
                            @else
                                <form method="POST" action="/music/cart/items" class="inline-form">
                                    <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                                    <input type="hidden" name="trackId" value="${track.id()}">
                                    <input class="qty-input" name="cdQty" type="number" min="0" max="${track.cdStock()}" value="${track.cdAvailable() ? 1 : 0}" aria-label="CD">
                                    <input class="qty-input" name="vinylQty" type="number" min="0" max="${track.vinylStock()}" value="0" aria-label="Vinyl">
                                    @if(track.mp3Available())
                                        <label><input type="checkbox" name="buyMp3" value="1"> MP3</label>
                                    @endif
                                    <button type="submit" class="btn btn-primary btn-sm">${I18n.t(session.locale(), "music.action.add_to_cart")}</button>
                                </form>
                            @endif
                        </td>
                    </tr>
                @endfor
                </tbody>
            </table>
        </section>
    `
)
