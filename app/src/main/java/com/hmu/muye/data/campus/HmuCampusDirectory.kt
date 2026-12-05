package com.hmu.muye.data.campus

import com.fengkao.timetable.data.model.PeriodTime

/**
 * 河南牧业经济学院（HMU）龙子湖校区静态速查数据与默认作息配置。
 */
object HmuCampusDirectory {

    const val LONGZIHU_CAMPUS_ID = "5cb0e792114a0e30e063cb1ea8c0e3bb"

    data class HmuBuilding(
        val id: String,
        val code: String,
        val name: String,
    )

    data class DirectoryEntry(
        val title: String,
        val detail: String,
        val copyText: String = "",
    )

    val LONGZIHU_BUILDINGS: List<HmuBuilding> = listOf(
        HmuBuilding("5cb12fea30420e4ce063cb1ea8c0d87c", "401", "1号教学楼"),
        HmuBuilding("5cb12fea30430e4ce063cb1ea8c0d87c", "402", "2号教学楼A座"),
        HmuBuilding("5cb12fea30450e4ce063cb1ea8c0d87c", "404", "2号教学楼B座"),
        HmuBuilding("5cb12fea30440e4ce063cb1ea8c0d87c", "403", "2号教学楼C座"),
        HmuBuilding("5cb12fea30480e4ce063cb1ea8c0d87c", "407", "生工组团A区"),
        HmuBuilding("5cb12fea30460e4ce063cb1ea8c0d87c", "405", "生工组团B区"),
        HmuBuilding("5cb12fea30470e4ce063cb1ea8c0d87c", "406", "生工组团C区"),
        HmuBuilding("5cb12fea304a0e4ce063cb1ea8c0d87c", "409", "生工组团"),
        HmuBuilding("5cb12fea30490e4ce063cb1ea8c0d87c", "408", "大学生活动中心"),
        HmuBuilding("5cb12fea30500e4ce063cb1ea8c0d87c", "504", "体育场馆"),
        HmuBuilding("5cb12fea304f0e4ce063cb1ea8c0d87c", "01", "畜产品研究院"),
        HmuBuilding("5cb12fea30510e4ce063cb1ea8c0d87c", "02", "苗圃"),
    )

    val DEFAULT_PERIOD_TIMES: List<PeriodTime> = listOf(
        PeriodTime(1, 8, 0, 8, 45),
        PeriodTime(2, 8, 55, 9, 40),
        PeriodTime(3, 10, 0, 10, 45),
        PeriodTime(4, 10, 55, 11, 40),
        PeriodTime(5, 11, 50, 12, 35),
        PeriodTime(6, 14, 30, 15, 15),
        PeriodTime(7, 15, 25, 16, 10),
        PeriodTime(8, 16, 30, 17, 15),
        PeriodTime(9, 17, 25, 18, 10),
        PeriodTime(10, 19, 0, 19, 45),
        PeriodTime(11, 19, 55, 20, 40),
        PeriodTime(12, 20, 50, 21, 35),
    )

    val CALENDAR_NOTES: List<DirectoryEntry> = listOf(
        DirectoryEntry("龙子湖参考作息", "上午 1-5 节 08:00–12:35 · 下午 6-9 节 14:30–18:10 · 晚上 10-12 节 19:00–21:35（单节 45 分钟，同步学习通课表自动校准）"),
        DirectoryEntry("教务系统入口", "超星综合教学管理：hnuahe.jw.chaoxing.com", "https://hnuahe.jw.chaoxing.com/admin/login"),
        DirectoryEntry("秋季学期参考", "一般 9 月初开课，共 16–18 教学周（可在「我的 → 学期设置」微调第一周周一）"),
        DirectoryEntry("春季学期参考", "一般 2 月末 / 3 月初开课，共 16–18 教学周"),
        DirectoryEntry("宿舍用电规则", "本校宿舍不收电费，无需电费充值"),
    )

    val LONGZIHU_PLACES: List<DirectoryEntry> = listOf(
        DirectoryEntry("龙子湖校区地址", "郑州市郑东新区龙子湖高校园区龙子湖北路 6 号"),
        DirectoryEntry("饮水设备", "慧生活 798（已升级 3.1.10 协议，支持启停、余额与账单查看）"),
        DirectoryEntry("浴室洗澡", "易校园获取 8 位动态用水码，在浴室水控机输入即可"),
    )

    val BUILTIN_PORTALS: List<QuickShortcut> = listOf(
        QuickShortcut(
            id = "builtin_jw",
            title = "超星教务网页端",
            subtitle = "hnuahe.jw.chaoxing.com",
            targetUri = "https://hnuahe.jw.chaoxing.com/admin/login",
            builtIn = true,
        ),
        QuickShortcut(
            id = "builtin_jwc",
            title = "河牧教务处官网",
            subtitle = "jwc.hnuahe.edu.cn",
            targetUri = "https://jwc.hnuahe.edu.cn/",
            builtIn = true,
        ),
        QuickShortcut(
            id = "builtin_home",
            title = "学校官网首页",
            subtitle = "www.hnuahe.edu.cn",
            targetUri = "https://www.hnuahe.edu.cn/",
            builtIn = true,
        ),
    )
}
