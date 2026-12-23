package com.guardian.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v1.18: fake-site warning for Belgium - the names Belgian scam SMS, mails and calls lean on.
 * Before release the new names and words were run over one million real site names (Cisco's top list):
 * not one real site was newly called fake.
 */
class V118Test {
    private fun fake(host: String) = FakeSites.lookalikeOf(host)?.name

    @Test fun theRealBelgianSitesAreNeverCalledFake() {
        val real = listOf(
            "itsme.be", "my.itsme.be", "itsme-id.com", "www.itsme-id.com", "belgianmobileid.be",
            "bpost.be", "www.bpost.be", "track.bpost.cloud", "bpostgroup.com",
            "belfius.be", "www.belfius.be", "kbc.be", "www.kbc.be", "kbc.com", "kbcbrussels.be", "cbc.be",
            "bnpparibasfortis.be", "bnpparibas.com", "hellobank.be", "argenta.be", "argenta.eu", "beobank.be",
            "crelan.be", "keytradebank.be", "bancontact.com", "payconiq.be", "payconiq.com",
            "cardstop.be", "card-stop.be",
            "proximus.be", "proximus.com", "telenet.be", "mijn.telenet.be", "mobilevikings.be",
            "minfin.fgov.be", "eservices.minfin.fgov.be", "financien.belgium.be", "myminfin.be",
            "www.ehealth.fgov.be", "economie.fgov.be", "doccle.be", "safeonweb.be",
            "engie.be", "engie.com", "luminus.be", "fluvius.be", "totalenergies.be", "eneco.be",
            "partenamut.be", "solidaris.be", "solidaris-vlaanderen.be",
            "coolblue.be", "coolblue.nl", "2dehands.be", "2ememain.be", "delhaize.be", "colruyt.be",
            "colruytgroup.com", "mondialrelay.be", "mondialrelay.fr", "mondial-relay.fr",
            "delijn.be", "de-lijn.be", "belgiantrain.be", "nmbs.be", "sncb.be",
            // real names that only LOOK like one of the new ones
            "engle.com", "tele-net.de",
        )
        for (h in real) assertNull(h, fake(h))
    }

    @Test fun lookAlikeLettersOfBelgianNames() {
        assertEquals("itsme", fake("ltsme.be"))                  // l for i
        assertEquals("bpost", fake("bp0st.be"))
        assertEquals("Belfius", fake("be1fius.com"))
        assertEquals("Proximus", fake("prox1mus.be"))
        assertEquals("Engie", fake("eng1e.be"))
        assertEquals("Card Stop", fake("card-stop.xyz"))         // the .be one may be their own; any other is not
    }

    @Test fun theRealAddressUsedAsDecoration() {
        assertEquals("itsme", fake("itsme.be.secure-id.top"))
        assertEquals("KBC", fake("www.kbc.be.touch-id.top"))
        assertEquals("bpost", fake("suivi.bpost.be.livraison-info.com"))
        assertEquals("Belgian government", fake("eservices.minfin.fgov.be.login-check.top"))
    }

    @Test fun belgianNamePlusAScamWordInDutchFrenchOrEnglish() {
        val scams = mapOf(
            "itsme-login.xyz" to "itsme", "itsme-verificatie.com" to "itsme",
            "bpost-colis.com" to "bpost", "bpost-pakket.info" to "bpost", "bpost-tracking.top" to "bpost",
            "belfius-securite.be" to "Belfius", "kbc-verificatie.be" to "KBC", "kbc-login.xyz" to "KBC",
            "bnpparibasfortis-connexion.com" to "BNP Paribas Fortis", "hellobank-paiement.com" to "Hello bank!",
            "beobank-update.net" to "Beobank", "cardstop-confirm.com" to "Card Stop",
            "bancontact-refund.com" to "Bancontact", "payconiq-betaling.be" to "Payconiq",
            "proximus-facture.com" to "Proximus", "mobilevikings-account.com" to "Mobile Vikings",
            "myminfin-remboursement.be" to "MyMinfin (tax office)",
            "myminfin-terugbetaling.com" to "MyMinfin (tax office)",
            "doccle-facture.com" to "Doccle", "engie-remboursement.com" to "Engie",
            "luminus-factuur.be" to "Luminus", "fluvius-betaling.com" to "Fluvius",
            "partenamut-remboursement.be" to "Partenamut", "coolblue-levering.com" to "Coolblue",
            "2dehands-betaling.be" to "2dehands", "delhaize-confirm.com" to "Delhaize",
            "mondialrelay-colis.fr" to "Mondial Relay", "delijn-refund.be" to "De Lijn",
            "sncb-remboursement.be" to "SNCB", "nmbs-terugbetaling.be" to "NMBS",
        )
        for ((h, name) in scams) assertEquals(h, name, fake(h))
    }

    @Test fun namesThatAreAlsoEverydayWordsNeedTwoScamWords() {
        assertNull(fake("argenta-login.com"))                              // Argenta is also silver, tiles, a town
        assertEquals("Argenta", fake("argenta-login-verify.com"))
        assertNull(fake("telenet-support.net"))                            // telecoms elsewhere use the word too
        assertEquals("Telenet", fake("telenet-factuur-betaling.com"))
    }

    @Test fun theNewWordsDoNotTouchOrdinarySites() {
        for (h in listOf("parcel-tracking.com", "my-delivery.be", "facture-en-ligne.fr", "pakket-volgen.nl",
                "amazon-delivery.com"))                                     // Amazon is an everyday word: needs two
            assertNull(h, fake(h))
    }
}
