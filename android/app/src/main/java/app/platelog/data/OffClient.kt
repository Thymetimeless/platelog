package app.platelog.data

/** Stub until the real client is written (see OffTypes.kt for the contract). */
class OffClient : OffApi {
    override suspend fun submit(account: OffAccount, product: OffProduct, photos: OffPhotos): OffResult =
        OffResult.Network("Not implemented yet.")
}
