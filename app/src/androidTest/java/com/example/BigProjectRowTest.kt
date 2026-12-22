package com.example

import android.util.Log
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.AnimScript
import com.example.data.OverlayLayer
import com.example.data.ProjectDef
import com.example.db.AppDatabase
import com.example.db.AppRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * L3.3 on an emulator: a project of 10,000 overlay layers, with text outside ASCII, is saved and read back through real Room.
 * The plain one-row read is tried too and its outcome only logged: it is the failure the slices exist for.
 */
@RunWith(AndroidJUnit4::class)
class BigProjectRowTest {

    @Test
    fun aProjectOfTenThousandLayersIsReadBack() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
        try {
            val repo = AppRepository(db)
            val layers = (0 until 10_000).map { i ->
                OverlayLayer(id = "s$i", type = "text", text = "h\u00e9 \uD83D\uDE00 $i", startSec = i * 0.1f, endSec = i * 0.1f + 1f)
            }
            val project = ProjectDef(id = "big", lastModifiedMs = 0L, script = AnimScript(overlayLayers = layers))
            val stamp = repo.saveProject(project)
            val length = db.projectDao().jsonLength("big") ?: 0
            val plain = runCatching {
                db.openHelper.readableDatabase.query("SELECT projectJson FROM projects WHERE id = 'big'").use { c ->
                    c.moveToFirst()
                    c.getString(0).length
                }
            }
            val t0 = System.nanoTime()
            val back = repo.getProject("big")
            val ms = (System.nanoTime() - t0) / 1_000_000
            Log.i("SMOKE", "SMOKE|bigrow|chars=$length|plainRead=${plain.exceptionOrNull()?.javaClass?.simpleName ?: "ok"}|slicedRead=${ms} ms")
            assertEquals(project.copy(lastModifiedMs = stamp), back)
        } finally {
            db.close()
        }
    }
}
