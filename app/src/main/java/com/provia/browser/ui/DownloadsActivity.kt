package com.provia.browser.ui

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.provia.browser.ProviaApp
import com.provia.browser.databinding.ActivityListPageBinding
import com.provia.browser.databinding.ItemSimpleRowBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DownloadsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityListPageBinding
    private val app: ProviaApp get() = application as ProviaApp
    private val dateFmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListPageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.apply(this, binding.pageRoot, app.prefs.darkMode)

        binding.tvPageTitle.text = "下载记录"
        binding.btnPageBack.setOnClickListener { finish() }
        binding.btnPageAction.visibility = View.VISIBLE
        binding.btnPageAction.text = "清空"
        binding.btnPageAction.setOnClickListener {
            app.db.clearDownloads()
            reload()
        }

        binding.rvPageList.layoutManager = LinearLayoutManager(this)
        reload()
    }

    private fun reload() {
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val records = app.db.getDownloads()
        binding.tvListEmpty.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
        binding.tvListEmpty.text = "暂无下载记录\n（也可在设置中切换外部下载器 1DM/ADM）"

        binding.rvPageList.adapter = object : RecyclerView.Adapter<RowVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                RowVH(ItemSimpleRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

            override fun getItemCount() = records.size

            override fun onBindViewHolder(holder: RowVH, position: Int) {
                val rec = records[position]
                val statusText = queryStatus(dm, rec.dmId)
                holder.b.tvRowBadge.text = "↓"
                holder.b.tvRowTitle.text = rec.title
                holder.b.tvRowSub.text = "$statusText · ${dateFmt.format(Date(rec.createdAt))}"
                holder.b.root.setOnClickListener {
                    runCatching {
                        val uri = dm.getUriForDownloadedFile(rec.dmId)
                        if (uri != null) {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, dm.getMimeTypeForDownloadedFile(rec.dmId) ?: "*/*")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        } else {
                            startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
                        }
                    }.onFailure {
                        Toast.makeText(this@DownloadsActivity, "无法打开文件", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun queryStatus(dm: DownloadManager, dmId: Long): String {
        val q = DownloadManager.Query().setFilterById(dmId)
        return dm.query(q)?.use { c ->
            if (!c.moveToFirst()) return "系统队列"
            val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            when (st) {
                DownloadManager.STATUS_SUCCESSFUL -> "已完成"
                DownloadManager.STATUS_RUNNING -> "下载中"
                DownloadManager.STATUS_PAUSED -> "已暂停"
                DownloadManager.STATUS_FAILED -> "失败"
                else -> "等待中"
            }
        } ?: "系统队列"
    }

    private class RowVH(val b: ItemSimpleRowBinding) : RecyclerView.ViewHolder(b.root)
}
