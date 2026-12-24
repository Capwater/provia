package com.provia.browser.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.provia.browser.ProviaApp
import com.provia.browser.R
import com.provia.browser.databinding.ActivityListPageBinding
import com.provia.browser.databinding.ItemSimpleRowBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BookmarksActivity : AppCompatActivity() {

    private lateinit var binding: ActivityListPageBinding
    private val app: ProviaApp get() = application as ProviaApp
    private var showingHistory = false
    private val dateFmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListPageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.apply(this, binding.pageRoot, app.prefs.darkMode)

        showingHistory = intent.getStringExtra("tab") == "hist"
        binding.tvPageTitle.visibility = View.GONE
        binding.segTabs.visibility = View.VISIBLE
        binding.segSpacer.visibility = View.VISIBLE
        binding.btnPageAction.visibility = View.VISIBLE
        binding.btnPageBack.setOnClickListener { finish() }

        binding.segFirst.setOnClickListener { showingHistory = false; reload() }
        binding.segSecond.setOnClickListener { showingHistory = true; reload() }
        binding.btnPageAction.setOnClickListener {
            if (showingHistory) {
                app.db.clearHistory()
                reload()
            }
        }

        binding.rvPageList.layoutManager = LinearLayoutManager(this)
        reload()
    }

    private fun reload() {
        val activeBg = R.drawable.bg_tab_row_active
        val textCol = ContextCompat.getColor(this, R.color.pv_text)
        val mutedCol = ContextCompat.getColor(this, R.color.pv_muted)

        binding.segFirst.setBackgroundResource(if (!showingHistory) activeBg else 0)
        binding.segFirst.setTextColor(if (!showingHistory) textCol else mutedCol)
        binding.segSecond.setBackgroundResource(if (showingHistory) activeBg else 0)
        binding.segSecond.setTextColor(if (showingHistory) textCol else mutedCol)
        binding.btnPageAction.text = if (showingHistory) "清空" else ""
        binding.btnPageAction.visibility = if (showingHistory) View.VISIBLE else View.INVISIBLE

        val rows = if (!showingHistory) {
            app.db.getBookmarks().map { Triple(it.id, it.title, it.url) }
        } else {
            app.db.getHistory().map {
                Triple(it.id, it.title, "${dateFmt.format(Date(it.visitedAt))} · ${it.url}")
            }
        }

        binding.tvListEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        binding.rvPageList.adapter = object : RecyclerView.Adapter<RowVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                RowVH(ItemSimpleRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

            override fun getItemCount() = rows.size

            override fun onBindViewHolder(holder: RowVH, position: Int) {
                val (id, title, sub) = rows[position]
                val rawUrl = if (showingHistory) sub.substringAfter(" · ") else sub
                holder.b.tvRowBadge.text = if (showingHistory) "↺" else title.take(1).uppercase(Locale.US)
                holder.b.tvRowTitle.text = title
                holder.b.tvRowSub.text = sub
                holder.b.root.setOnClickListener {
                    startActivity(Intent(this@BookmarksActivity, MainActivity::class.java).apply {
                        data = Uri.parse(rawUrl)
                    })
                    finish()
                }
                if (!showingHistory) {
                    holder.b.tvRowAction.visibility = View.VISIBLE
                    holder.b.tvRowAction.text = "删除"
                    holder.b.tvRowAction.setOnClickListener {
                        app.db.deleteBookmark(id)
                        reload()
                    }
                } else {
                    holder.b.tvRowAction.visibility = View.GONE
                }
            }
        }
    }

    private class RowVH(val b: ItemSimpleRowBinding) : RecyclerView.ViewHolder(b.root)
}
