package com.rhodes.privatechat

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.rhodes.privatechat.shared.db.*
import com.rhodes.privatechat.shared.data.ChatRepository
import com.rhodes.privatechat.shared.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MessageQuoteIntegrationTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun wrapper(db: RhodesDatabase)=DatabaseWrapper::class.java
        .getDeclaredConstructor(Context::class.java,RhodesDatabase::class.java).apply {isAccessible=true}.newInstance(context,db)
    @Test fun migrationFromPreviousSchemaPreservesRowsAndOnlyAddsNullQuote() {
        val name="quote-migration-fixture.db";context.deleteDatabase(name)
        val file=context.getDatabasePath(name);file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file,null).use {db ->
            db.execSQL("CREATE TABLE chat_messages(id INTEGER NOT NULL PRIMARY KEY,sessionId TEXT NOT NULL,senderId TEXT NOT NULL DEFAULT '',senderName TEXT NOT NULL,content TEXT NOT NULL,type TEXT NOT NULL DEFAULT 'text',mode TEXT NOT NULL DEFAULT 'online',emotion TEXT NOT NULL DEFAULT '',activity TEXT NOT NULL DEFAULT '',location TEXT NOT NULL DEFAULT '',narration TEXT NOT NULL DEFAULT '',segmentGroup TEXT NOT NULL DEFAULT '',intimacyChange INTEGER NOT NULL DEFAULT 0,timestamp INTEGER NOT NULL DEFAULT 0,isMe INTEGER NOT NULL)")
            db.execSQL("INSERT INTO chat_messages(id,sessionId,senderName,content,isMe) VALUES(7,'old','博士','旧数据原文',1)")
            db.version=24
        }
        try { AndroidSqliteDriver(RhodesDatabase.Schema,context,name).use {driver ->
            val rows=RhodesDatabase(driver).chatMessagesQueries.getAllMessagesForBackup().executeAsList()
            assertEquals(1,rows.size);assertEquals(7L,rows[0].id);assertEquals("旧数据原文",rows[0].content);assertNull(rows[0].quoteJson)
        } } finally {context.deleteDatabase(name)}
    }
    @Test fun portableRestoreKeepsBothOldAndQuotedMessages()=runBlocking {
        AndroidSqliteDriver(RhodesDatabase.Schema,context,null).use {driver ->
            val repo=ChatRepository(wrapper(RhodesDatabase(driver)))
            val q=MessageQuote(senderName="凯尔希",text="原话").encoded()
            val old=com.rhodes.privatechat.data.MessageExport(1,"old",senderName="博士",content="老正文",isMe=true)
            val quoted=com.rhodes.privatechat.data.MessageExport(2,"new",senderName="博士",content="新正文",isMe=true,quoteJson=q)
            val payload=com.rhodes.privatechat.data.backup.BackupPayload(content=com.rhodes.privatechat.data.ExportPayload(type="full_backup",messages=listOf(old,quoted)))
            com.rhodes.privatechat.data.backup.RestoreDatabaseExecutor(repo).restore(payload)
            assertNull(repo.getMessageById(1)!!.quoteJson)
            assertEquals("老正文",repo.getMessageById(1)!!.content)
            assertEquals(q,repo.getMessageById(2)!!.quoteJson)
        }
    }
    @Test fun snapshotSurvivesSourceDeletionRetryAndArchiveRestore()=runBlocking {
        AndroidSqliteDriver(RhodesDatabase.Schema,context,null).use {driver ->
            val db=RhodesDatabase(driver);val repo=ChatRepository(wrapper(db))
            val quote=MessageQuote(senderName="凯尔希",text="先休息").encoded()
            repo.messages.restoreMessage(ChatMessage(1,"q",senderName="凯尔希",content="先休息",isMe=false))
            repo.messages.restoreMessage(ChatMessage(2,"q",senderName="博士",content="好的",isMe=true,quoteJson=quote))
            db.chatMessagesQueries.deleteMessage(1)
            repo.updateMessageType(2,"send_failed");repo.updateMessageType(2,"text")
            assertEquals(quote,repo.getMessageById(2)!!.quoteJson)
            assertEquals(quote,repo.getAllMessagesForBackup().single().quoteJson)
            repo.restoreChatArchive("q","kaltsit",null,listOf(repo.getMessageById(2)!!),Memory(sessionId="q",operatorId="kaltsit",type=MemoryType.SHORT_TERM,content="摘要"))
            assertEquals(quote,repo.getMessageById(2)!!.quoteJson)
            assertEquals("好的",repo.getMessageById(2)!!.content)
        }
    }
}
