package app.kinostash.desktop

import app.kinostash.android.data.ReleaseName
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNameTest {
    @Test fun dottedNamesBecomeWords() {
        assertEquals(
            "The Shawshank Redemption 1994 2160p BluRay REMUX HEVC DTS-HD MA 5.1-FGT",
            ReleaseName.readable("The.Shawshank.Redemption.1994.2160p.BluRay.REMUX.HEVC.DTS-HD.MA.5.1-FGT\n👤 93 💾 57.98 GB ⚙️ TorrentsDB"),
        )
        assertEquals("Some_Show S01E02 1080p WEB H.264".replace('_', ' '), ReleaseName.readable("Some_Show.S01E02.1080p.WEB.H.264.mkv"))
        assertEquals("Dune Part Two 2024 Atmos 7.1", ReleaseName.readable("Dune.Part.Two.2024.Atmos.7.1.mkv"))
    }

    @Test fun ordinaryTitlesStayAsTheyAre() {
        assertEquals("The Shawshank Redemption (1994) 1080p BrRip - 1.6GB - YIFY", ReleaseName.readable("The Shawshank Redemption (1994) 1080p BrRip - 1.6GB - YIFY\n👤 614"))
        assertEquals("", ReleaseName.readable(""))
        assertEquals("Mr. Robot S01", ReleaseName.readable("\nMr. Robot S01"))
    }
}
