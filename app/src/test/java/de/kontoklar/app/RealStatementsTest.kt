package de.kontoklar.app

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the PDF parsers against private statements that must never enter the repository.
 *
 * Point KONTOKLAR_STATEMENT_DIR at a folder of `.txt` files made with PDFBox 2.0.27
 * (`java -jar pdfbox-app-2.0.27.jar ExtractText in.pdf out.txt`), the text the app itself extracts.
 * Only file names, counts and error messages are printed.
 */
class RealStatementsTest {
    @Test fun readsEveryPrivateStatement() {
        val directory = System.getenv("KONTOKLAR_STATEMENT_DIR")?.let(::File)
        assumeTrue("KONTOKLAR_STATEMENT_DIR ist nicht gesetzt.", directory != null)
        val files = directory!!.listFiles { file -> file.extension == "txt" }.orEmpty().sortedBy(File::getName)
        assertTrue("Keine .txt-Auszüge in $directory", files.isNotEmpty())
        val failures = files.mapNotNull { file ->
            runCatching { parseBankStatementText(file.readText()) }
                .onSuccess { println("OK ${file.name}: ${it.transactions.size}, ohne IBAN ${it.transactions.count { row -> row.accountIban.isBlank() }}") }
                .exceptionOrNull()?.takeIf { it.message != NO_STATEMENT_BOOKINGS }?.let { "${file.name}: ${it.message}" }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
