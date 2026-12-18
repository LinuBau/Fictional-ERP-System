@import erp.fw.auth.SessionInfoWorkflow.SessionView
@import erp.fw.web.I18n
@import erp.pilot.music.model.CatalogModels.CartLineView
@import erp.pilot.music.model.CatalogModels.CartView

@param SessionView session
@param CartView cart
@param String idempotencyKey
@param String flashMessage = null
@param String errorMessage = null

@template.layout(
    pageTitle = I18n.t(session.locale(), "music.cart.title"),
    locale = session.locale(),
    session = session,
    flashMessage = flashMessage,
    errorMessage = errorMessage,
    content = @`
        <section class="card">
            <h1>${I18n.t(session.locale(), "music.cart.title")}</h1>
            @if(cart.items().isEmpty())
                <p class="muted">${I18n.t(session.locale(), "music.cart.empty")}</p>
                <a href="/music/catalog" class="btn btn-primary btn-sm">${I18n.t(session.locale(), "music.invoice.back_catalog")}</a>
            @else
                <div class="table-wrap">
                    <table class="data-table">
                        <thead>
                        <tr>
                            <th>${I18n.t(session.locale(), "music.col.title")}</th>
                            <th>${I18n.t(session.locale(), "music.col.artist")}</th>
                            <th>CD</th>
                            <th>Vinyl</th>
                            <th>MP3</th>
                            <th>${I18n.t(session.locale(), "music.cart.total")}</th>
                            <th>${I18n.t(session.locale(), "music.col.actions")}</th>
                        </tr>
                        </thead>
                        <tbody>
                        @for(CartLineView item : cart.items())
                            <tr>
                                <td>${item.songTitle()}</td>
                                <td>${item.artist()}</td>
                                <td colspan="3">
                                    <form method="POST" action="/music/cart/items" class="inline-form">
                                        <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                                        <input type="hidden" name="trackId" value="${item.trackId()}">
                                        <input class="qty-input" name="cdQty" type="number" min="0" max="${item.availableCdStock()}" value="${item.cdQty()}">
                                        <input class="qty-input" name="vinylQty" type="number" min="0" max="${item.availableVinylStock()}" value="${item.vinylQty()}">
                                        @if(item.mp3Available())
                                            <label><input type="checkbox" name="buyMp3" value="1" checked="${item.buyMp3()}"> MP3</label>
                                        @endif
                                        <button type="submit" class="btn btn-secondary btn-sm">${I18n.t(session.locale(), "music.cart.update")}</button>
                                    </form>
                                </td>
                                <td><strong>${item.lineTotal()} €</strong></td>
                                <td>
                                    <form method="POST" action="/music/cart/items/${item.trackId()}/remove" class="inline-form">
                                        <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                                        <button type="submit" class="btn btn-danger btn-sm">${I18n.t(session.locale(), "music.cart.remove")}</button>
                                    </form>
                                </td>
                            </tr>
                        @endfor
                        </tbody>
                    </table>
                </div>
                <p class="invoice-total">${I18n.t(session.locale(), "music.cart.total")}: ${cart.grandTotal()} €</p>
            @endif
        </section>

        @if(!cart.items().isEmpty())
            <section class="card">
                <h2>${I18n.t(session.locale(), "music.cart.checkout")}</h2>
                <form method="POST" action="/music/orders" class="stack-form">
                    <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                    <input type="hidden" name="_idempotencyKey" value="${idempotencyKey}">
                    <div class="form-grid">
                        <div class="form-field">
                            <label for="customerName">${I18n.t(session.locale(), "music.cart.customer_name")}</label>
                            <input id="customerName" name="customerName" type="text" value="${session.username()}" required>
                        </div>
                        <div class="form-field">
                            <label for="billingAddress">${I18n.t(session.locale(), "music.cart.billing_address")}</label>
                            <input id="billingAddress" name="billingAddress" type="text" required>
                        </div>
                    </div>
                    <button type="submit" class="btn btn-primary">${I18n.t(session.locale(), "music.cart.place_order")}</button>
                </form>
            </section>
        @endif
    `
)
