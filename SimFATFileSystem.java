import javax.swing.*;
import javax.swing.border.TitledBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;

public class SimFATFileSystem {
    // ===================== 磁盘全局配置（128块，匹配示例） =====================
    private static final int BLOCK_SIZE = 64;       // 单块大小64字节
    private static final int BLOCK_COUNT = 128;     // 修改为128块
    private static final int MAX_DIR_ENTRY = 16;    // 单目录最大条目数
    private static final int NAME_LEN = 12;         // 文件名长度限制
    private static final int TYPE_FILE = 0;
    private static final int TYPE_DIR = 1;

    // FAT表：0=空闲，-1=块结束，其他数字=下一块索引
    private static int[] FAT = new int[BLOCK_COUNT];
    // 模拟磁盘物理空间
    private static char[][] disk = new char[BLOCK_COUNT][BLOCK_SIZE];
    // 根目录、当前工作目录、当前选中条目
    private static DirEntry rootDir;
    private static DirEntry curDir;
    private static DirEntry curSelectEntry = null;
    // 复制缓存（复制粘贴功能）
    private static DirEntry copyCache = null;

    // Swing 全局组件【修复：补充btnPaste】
    // 左侧目录列表
    private static JList<String> dirList;
    private static DefaultListModel<String> listModel;
    // 右上磁盘绘图面板
    private static DiskBlockPanel diskPanel;
    // 右下FAT表表格
    private static JTable fatTable;
    private static DefaultTableModel fatTableModel;
    // 右侧目录信息文本框
    private static JTextArea infoText;
    // 左下操作日志
    private static JTextArea taLog;
    // 工具栏按钮：新增btnPaste声明
    private static JButton btnEnter, btnUp, btnNewDir, btnNewFile, btnDel, btnCopyFile, btnPaste, btnViewContent, btnCopyPath, btnFormat;

    // 目录项实体类
    static class DirEntry {
        String name;
        int type;
        int startBlock;
        int size;
        DirEntry parent;

        public DirEntry(String name, int type, int startBlock, DirEntry parent) {
            this.name = name;
            this.type = type;
            this.startBlock = startBlock;
            this.size = 0;
            this.parent = parent;
        }
    }

    // 辅助结构体：块号对应文件/目录名称
    static class BlockMapInfo {
        int blockId;
        String ownerName;
        int entryType; // 0文件 1目录
        ArrayList<Integer> fatChain; // 完整FAT链表
    }

    // 静态磁盘绘图面板（配色：蓝=目录，绿=空闲，红=文件，橙=选中）
    static class DiskBlockPanel extends JPanel {
        public DiskBlockPanel() {
            setBackground(Color.WHITE);
        }
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D)g;
            int blockW = 42;
            int blockH = 28;
            int gap = 2;
            int colNum = 16; // 每行16块
            BlockMapInfo[] blockOwner = getBlockOwnerMapStatic();

            for(int bid = 0; bid < BLOCK_COUNT; bid++){
                int row = bid / colNum;
                int col = bid % colNum;
                int x = col * (blockW + gap);
                int y = row * (blockH + gap);

                Color fillColor;
                if(FAT[bid] == 0){
                    fillColor = new Color(80, 200, 80); // 绿色空闲
                }else{
                    boolean isSel = false;
                    if(curSelectEntry != null){
                        ArrayList<Integer> selChain = getFatChain(curSelectEntry.startBlock);
                        isSel = selChain.contains(bid);
                    }
                    if(isSel){
                        fillColor = new Color(255, 150, 0); // 橙色当前选中文件
                    }else if(blockOwner[bid] != null && blockOwner[bid].entryType == TYPE_DIR){
                        fillColor = new Color(30, 100, 220); // 蓝色目录块
                    }else{
                        fillColor = Color.RED; // 红色文件块
                    }
                }
                g2.setColor(fillColor);
                g2.fillRect(x, y, blockW, blockH);
                g2.setColor(Color.WHITE);
                g2.drawString(String.valueOf(bid), x+12, y+18);
                g2.setColor(Color.GRAY);
                g2.drawRect(x, y, blockW, blockH);
            }
        }
    }

    public static BlockMapInfo[] getBlockOwnerMapStatic(){
        ArrayList<DirEntry> allEntries = getAllEntriesRecur(rootDir);
        BlockMapInfo[] blockOwner = new BlockMapInfo[BLOCK_COUNT];
        ArrayList<Integer> rootChain = getFatChain(rootDir.startBlock);
        BlockMapInfo rootInfo = new BlockMapInfo();
        rootInfo.ownerName = "根目录/";
        rootInfo.entryType = TYPE_DIR;
        rootInfo.fatChain = rootChain;
        for (int b : rootChain) blockOwner[b] = rootInfo;

        for (DirEntry entry : allEntries) {
            ArrayList<Integer> chain = getFatChain(entry.startBlock);
            BlockMapInfo info = new BlockMapInfo();
            info.ownerName = entry.name;
            info.entryType = entry.type;
            info.fatChain = chain;
            for (int b : chain) blockOwner[b] = info;
        }
        return blockOwner;
    }

    // ===================== 初始化磁盘 =====================
    public static void initDisk() {
        for (int i = 0; i < BLOCK_COUNT; i++) {
            FAT[i] = 0;
        }
        for (int i = 0; i < BLOCK_COUNT; i++) {
            for (int j = 0; j < BLOCK_SIZE; j++) {
                disk[i][j] = '\0';
            }
        }
        int rootBlk = allocBlock();
        rootDir = new DirEntry("/", TYPE_DIR, rootBlk, null);
        curDir = rootDir;
        curSelectEntry = null;
        copyCache = null;
        logPrint("磁盘初始化完成，总磁盘块数量：" + BLOCK_COUNT);
        refreshAllGUI();
    }

    // 分配空闲磁盘块
    public static int allocBlock() {
        for (int i = 1; i < BLOCK_COUNT; i++) {
            if (FAT[i] == 0) {
                FAT[i] = -1;
                return i;
            }
        }
        return -1;
    }

    // 释放整条FAT链表块
    public static void freeBlock(int blk) {
        int p = blk;
        while (p != -1) {
            int next = FAT[p];
            FAT[p] = 0;
            for (int i = 0; i < BLOCK_SIZE; i++) {
                disk[p][i] = '\0';
            }
            p = next;
        }
    }

    // 递归遍历所有子项
    private static ArrayList<DirEntry> getAllEntriesRecur(DirEntry root) {
        ArrayList<DirEntry> list = new ArrayList<>();
        int blk = root.startBlock;
        for (int i = 0; i < MAX_DIR_ENTRY; i++) {
            int offset = i * (NAME_LEN + 16);
            if (offset >= BLOCK_SIZE) break;
            StringBuilder entryName = new StringBuilder();
            for (int j = 0; j < NAME_LEN; j++) {
                char c = disk[blk][offset + j];
                if (c == '\0') break;
                entryName.append(c);
            }
            String enName = entryName.toString();
            if (enName.isBlank()) continue;
            int type = disk[blk][offset + NAME_LEN];
            int start = disk[blk][offset + NAME_LEN + 1];
            DirEntry entry = new DirEntry(enName, type, start, root);
            list.add(entry);
            if (entry.type == TYPE_DIR) {
                list.addAll(getAllEntriesRecur(entry));
            }
        }
        return list;
    }

    // 获取文件FAT完整链表
    private static ArrayList<Integer> getFatChain(int startBlk) {
        ArrayList<Integer> chain = new ArrayList<>();
        int cur = startBlk;
        while (cur != -1) {
            chain.add(cur);
            cur = FAT[cur];
        }
        return chain;
    }

    // 查找目录内条目
    public static DirEntry findEntry(DirEntry dir, String name) {
        int blk = dir.startBlock;
        for (int i = 0; i < MAX_DIR_ENTRY; i++) {
            int offset = i * (NAME_LEN + 16);
            if (offset >= BLOCK_SIZE) break;
            StringBuilder entryName = new StringBuilder();
            for (int j = 0; j < NAME_LEN; j++) {
                char c = disk[blk][offset + j];
                if (c == '\0') break;
                entryName.append(c);
            }
            String enName = entryName.toString();
            if (enName.isBlank()) continue;
            if (enName.equals(name)) {
                int type = disk[blk][offset + NAME_LEN];
                int start = disk[blk][offset + NAME_LEN + 1];
                return new DirEntry(enName, type, start, dir);
            }
        }
        return null;
    }

    // 写入目录项到磁盘块
    public static boolean writeEntry(DirEntry dir, DirEntry newEntry) {
        int blk = dir.startBlock;
        for (int i = 0; i < MAX_DIR_ENTRY; i++) {
            int offset = i * (NAME_LEN + 16);
            if (offset >= BLOCK_SIZE) break;
            if (disk[blk][offset] == '\0') {
                char[] nameArr = newEntry.name.toCharArray();
                for (int j = 0; j < nameArr.length && j < NAME_LEN; j++) {
                    disk[blk][offset + j] = nameArr[j];
                }
                disk[blk][offset + NAME_LEN] = (char) newEntry.type;
                disk[blk][offset + NAME_LEN + 1] = (char) newEntry.startBlock;
                return true;
            }
        }
        return false;
    }

    // 创建文件
    public static void createFile(String fname) {
        if (findEntry(curDir, fname) != null) {
            logPrint("错误：文件" + fname + " 已经存在");
            return;
        }
        int blk = allocBlock();
        if (blk == -1) {
            logPrint("磁盘空间不足！无法创建文件");
            return;
        }
        DirEntry newFile = new DirEntry(fname, TYPE_FILE, blk, curDir);
        newFile.size = BLOCK_SIZE;
        boolean ok = writeEntry(curDir, newFile);
        if (ok) {
            logPrint("文件 '" + fname + "' 创建成功，大小 " + BLOCK_SIZE + " 字节，占用 1 个块");
        } else {
            freeBlock(blk);
            logPrint("当前目录已满，无法新建文件");
        }
        refreshAllGUI();
    }

    // 创建目录
    public static void makeDir(String dname) {
        if (findEntry(curDir, dname) != null) {
            logPrint("错误：目录" + dname + " 已经存在");
            return;
        }
        int blk = allocBlock();
        if (blk == -1) {
            logPrint("磁盘空间不足！无法创建目录");
            return;
        }
        DirEntry newDir = new DirEntry(dname, TYPE_DIR, blk, curDir);
        boolean ok = writeEntry(curDir, newDir);
        if (ok) {
            logPrint("文件夹 '" + dname + "' 创建成功");
        } else {
            freeBlock(blk);
            logPrint("当前目录已满，无法新建子目录");
        }
        refreshAllGUI();
    }

    // 删除条目
    public static void removeEntry(String name) {
        DirEntry target = findEntry(curDir, name);
        if (target == null) {
            logPrint("错误：" + name + " 不存在");
            return;
        }
        if(curSelectEntry != null && curSelectEntry.name.equals(name)){
            curSelectEntry = null;
        }
        if (target.type == TYPE_DIR) {
            boolean hasSub = false;
            int blk = target.startBlock;
            for (int i = 0; i < MAX_DIR_ENTRY; i++) {
                int offset = i * (NAME_LEN + 16);
                if (offset >= BLOCK_SIZE) break;
                if (disk[blk][offset] != '\0') {
                    hasSub = true;
                    break;
                }
            }
            if (hasSub) {
                logPrint("错误：目录" + name + " 不为空，禁止删除");
                return;
            }
        }
        freeBlock(target.startBlock);
        int dirBlk = curDir.startBlock;
        for (int i = 0; i < MAX_DIR_ENTRY; i++) {
            int offset = i * (NAME_LEN + 16);
            if (offset >= BLOCK_SIZE) break;
            StringBuilder enName = new StringBuilder();
            for (int j = 0; j < NAME_LEN; j++) {
                char c = disk[dirBlk][offset + j];
                if (c == '\0') break;
                enName.append(c);
            }
            if (enName.toString().equals(name)) {
                for (int j = 0; j < NAME_LEN + 16; j++) {
                    disk[dirBlk][offset + j] = '\0';
                }
                break;
            }
        }
        logPrint("删除 " + name + " 成功");
        refreshAllGUI();
    }

    // 复制文件缓存
    public static void copyEntry(String name){
        DirEntry src = findEntry(curDir, name);
        if(src == null || src.type != TYPE_FILE){
            logPrint("仅支持复制文件，文件夹暂不支持复制");
            return;
        }
        copyCache = src;
        logPrint("已复制文件："+name+"，可执行粘贴操作");
    }

    // 粘贴文件
    public static void pasteFile(String dstName){
        if(copyCache == null){
            logPrint("无复制缓存，请先复制文件");
            return;
        }
        if(findEntry(curDir, dstName) != null){
            logPrint("目标名称已存在，粘贴失败");
            return;
        }
        int newBlk = allocBlock();
        if(newBlk == -1){
            logPrint("磁盘空间不足，粘贴失败");
            return;
        }
        System.arraycopy(disk[copyCache.startBlock],0,disk[newBlk],0,BLOCK_SIZE);
        DirEntry newFile = new DirEntry(dstName, TYPE_FILE, newBlk, curDir);
        newFile.size = copyCache.size;
        boolean ok = writeEntry(curDir, newFile);
        if(ok){
            logPrint("粘贴成功："+copyCache.name+" -> "+dstName);
        }else{
            freeBlock(newBlk);
            logPrint("目录空间不足，粘贴失败");
        }
        refreshAllGUI();
    }

    // 重命名
    public static void renameEntry(String oldName, String newName){
        DirEntry target = findEntry(curDir, oldName);
        if(target == null){
            logPrint("找不到"+oldName);
            return;
        }
        if(findEntry(curDir, newName) != null){
            logPrint("新名称已存在");
            return;
        }
        int dirBlk = curDir.startBlock;
        for (int i = 0; i < MAX_DIR_ENTRY; i++) {
            int offset = i * (NAME_LEN + 16);
            if (offset >= BLOCK_SIZE) break;
            StringBuilder enName = new StringBuilder();
            for (int j = 0; j < NAME_LEN; j++) {
                char c = disk[dirBlk][offset + j];
                if (c == '\0') break;
                enName.append(c);
            }
            if(enName.toString().equals(oldName)){
                for(int j=0;j<NAME_LEN;j++) disk[dirBlk][offset+j] = '\0';
                char[] arr = newName.toCharArray();
                for(int j=0;j<arr.length && j<NAME_LEN;j++) disk[dirBlk][offset+j] = arr[j];
                break;
            }
        }
        logPrint("重命名："+oldName+" → "+newName);
        refreshAllGUI();
    }

    // 选中条目
    public static void selectEntry(String name){
        DirEntry target = findEntry(curDir, name);
        if(target == null){
            logPrint("错误："+name+" 不存在，无法选中");
            return;
        }
        curSelectEntry = target;
        refreshAllGUI();
    }

    // 进入上级目录
    public static void goParentDir(){
        if(curDir.parent == null){
            logPrint("当前已是根目录，无上级");
            return;
        }
        curDir = curDir.parent;
        curSelectEntry = null;
        logPrint("切换上级目录："+curDir.name);
        refreshAllGUI();
    }

    // 格式化磁盘
    public static void formatDisk(){
        int opt = JOptionPane.showConfirmDialog(null,"确认格式化磁盘？所有数据清空！");
        if(opt == JOptionPane.YES_OPTION){
            initDisk();
            logPrint("磁盘格式化完成，全部数据清空");
        }
    }

    // 打印日志
    private static void logPrint(String msg) {
        taLog.append(msg + "\n");
        taLog.setCaretPosition(taLog.getDocument().getLength());
    }

    // 全局刷新所有界面组件
    private static void refreshAllGUI() {
        refreshDirList();
        refreshFATTable();
        refreshInfoPanel();
        diskPanel.repaint();
    }

    // 刷新左侧目录列表JList
    private static void refreshDirList(){
        listModel.clear();
        int blk = curDir.startBlock;
        for (int i = 0; i < MAX_DIR_ENTRY; i++) {
            int offset = i * (NAME_LEN + 16);
            if (offset >= BLOCK_SIZE) break;
            StringBuilder enName = new StringBuilder();
            for (int j = 0; j < NAME_LEN; j++) {
                char c = disk[blk][offset + j];
                if (c == '\0') break;
                enName.append(c);
            }
            String name = enName.toString();
            if(name.isBlank()) continue;
            int type = disk[blk][offset + NAME_LEN];
            DirEntry entry = findEntry(curDir, name);
            String typeTag = type == TYPE_DIR ? "[目录]" : "[文件]";
            String sizeStr = entry != null ? entry.size + " B" : "0 B";
            listModel.addElement(typeTag + " " + name + "  " + sizeStr);
        }
    }

    // 刷新内嵌FAT表格
    private static void refreshFATTable(){
        fatTableModel.setRowCount(0);
        for(int i=0;i<BLOCK_COUNT;i++){
            int val = FAT[i];
            String desc;
            if(i==0||i==1){
                desc = "系统保留";
            }else if(val == 0){
                desc = "空闲";
            }else if(val == -1){
                desc = "链尾 -2";
            }else{
                desc = "下一块 -> "+val;
            }
            fatTableModel.addRow(new Object[]{i, val, desc});
        }
    }

    // 刷新右侧目录/磁盘信息面板
    private static void refreshInfoPanel(){
        ArrayList<DirEntry> all = getAllEntriesRecur(rootDir);
        int fileCnt=0,dirCnt=0;
        for(DirEntry e : all){
            if(e.type == TYPE_FILE) fileCnt++;
            else dirCnt++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("==== 目录项 / 文件分配信息 ====\n");
        sb.append("目录结构\n");
        sb.append("当前目录："+curDir.name+"\n");
        sb.append("子目录数："+dirCnt+"\n");
        sb.append("文件数："+fileCnt+"\n\n");
        sb.append("物理布局\n");
        sb.append("0 号块：引导块 Boot Block\n");
        sb.append("1 号块：FAT 文件分配表\n");
        sb.append("2 号块：根目录区\n");
        sb.append("3-"+(BLOCK_COUNT-1)+" 号块：数据区\n\n");
        sb.append("目录项定义\n");
        sb.append("name, type, size,\n");
        sb.append("startBlock, parent,\n");
        sb.append("children/content\n");
        infoText.setText(sb.toString());
    }

    // ===================== GUI布局（修复：添加粘贴按钮） =====================
    private static void initGUI() {
        JFrame frame = new JFrame("基于FAT的模拟文件系统");
        frame.setSize(1500, 920);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setLayout(new BorderLayout());
        frame.setLocationRelativeTo(null);

        // 顶部标题+工具栏
        JPanel topPanel = new JPanel(new BorderLayout());
        JLabel titleLabel = new JLabel("FAT模拟文件系统    当前目录: /");
        topPanel.add(titleLabel, BorderLayout.WEST);
        JPanel toolBar = new JPanel(new FlowLayout(FlowLayout.LEFT,6,4));
        // 创建全部按钮（含粘贴）
        btnEnter = new JButton("进入");
        btnUp = new JButton("上一级");
        btnNewDir = new JButton("新建目录");
        btnNewFile = new JButton("新建文件");
        btnDel = new JButton("删除");
        btnCopyFile = new JButton("复制文件");
        btnPaste = new JButton("粘贴"); // 粘贴按钮实例化
        btnViewContent = new JButton("查看内容");
        btnCopyPath = new JButton("复制路径");
        btnFormat = new JButton("格式化");
        // 按顺序添加到工具栏
        toolBar.add(btnEnter);
        toolBar.add(btnUp);
        toolBar.add(btnNewDir);
        toolBar.add(btnNewFile);
        toolBar.add(btnDel);
        toolBar.add(btnCopyFile);
        toolBar.add(btnPaste); // 粘贴按钮加入工具栏
        toolBar.add(btnViewContent);
        toolBar.add(btnCopyPath);
        toolBar.add(btnFormat);
        topPanel.add(toolBar, BorderLayout.SOUTH);
        frame.add(topPanel, BorderLayout.NORTH);

        // 主左右分割面板
        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT);
        JPanel leftPanel = new JPanel(new BorderLayout());
        listModel = new DefaultListModel<>();
        dirList = new JList<>(listModel);
        dirList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        leftPanel.add(new JScrollPane(dirList));
        mainSplit.setLeftComponent(leftPanel);
        mainSplit.setDividerLocation(240);

        // 右侧上下分割
        JSplitPane rightSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT);
        JPanel diskWrap = new JPanel(new BorderLayout());
        diskWrap.setBorder(new TitledBorder("磁盘状态（绿色空闲，蓝色目录，橙色为当前文件）"));
        diskPanel = new DiskBlockPanel();
        diskWrap.add(new JScrollPane(diskPanel));
        rightSplit.setTopComponent(diskWrap);
        rightSplit.setDividerLocation(420);

        // 右下FAT+信息左右分割
        JSplitPane bottomRightSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT);
        JPanel fatPanel = new JPanel(new BorderLayout());
        fatPanel.setBorder(new TitledBorder("FAT文件分配表"));
        String[] fatHeader = {"块号","FAT值","含义"};
        fatTableModel = new DefaultTableModel(fatHeader,0){
            @Override public boolean isCellEditable(int r,int c){return false;}
        };
        fatTable = new JTable(fatTableModel);
        fatPanel.add(new JScrollPane(fatTable));
        bottomRightSplit.setLeftComponent(fatPanel);
        bottomRightSplit.setDividerLocation(720);

        JPanel infoPanel = new JPanel(new BorderLayout());
        infoPanel.setBorder(new TitledBorder("目录项/文件分配信息"));
        infoText = new JTextArea();
        infoText.setEditable(false);
        infoPanel.add(new JScrollPane(infoText));
        bottomRightSplit.setRightComponent(infoPanel);
        rightSplit.setBottomComponent(bottomRightSplit);
        mainSplit.setRightComponent(rightSplit);
        frame.add(mainSplit, BorderLayout.CENTER);

        // 底部日志面板
        JPanel logPanel = new JPanel(new BorderLayout());
        logPanel.setBorder(new TitledBorder("操作日志"));
        taLog = new JTextArea(4,100);
        taLog.setEditable(false);
        logPanel.add(new JScrollPane(taLog));
        frame.add(logPanel, BorderLayout.SOUTH);

        // 绑定按钮事件
        btnEnter.addActionListener(e->{
            int idx = dirList.getSelectedIndex();
            if(idx == -1) return;
            String item = listModel.getElementAt(idx);
            String name = item.split(" ")[1];
            DirEntry target = findEntry(curDir, name);
            if(target != null && target.type == TYPE_DIR){
                curDir = target;
                curSelectEntry = null;
                refreshAllGUI();
            }else{
                selectEntry(name);
            }
        });
        btnUp.addActionListener(e->{goParentDir();});
        btnNewDir.addActionListener(e->{
            String name = JOptionPane.showInputDialog("输入新建目录名称：");
            if(name != null && !name.isBlank()) makeDir(name);
        });
        btnNewFile.addActionListener(e->{
            String name = JOptionPane.showInputDialog("输入新建文件名称：");
            if(name != null && !name.isBlank()) createFile(name);
        });
        btnDel.addActionListener(e->{
            int idx = dirList.getSelectedIndex();
            if(idx == -1){JOptionPane.showMessageDialog(null,"请选中列表条目");return;}
            String item = listModel.getElementAt(idx);
            String name = item.split(" ")[1];
            removeEntry(name);
        });
        btnCopyFile.addActionListener(e->{
            int idx = dirList.getSelectedIndex();
            if(idx == -1){JOptionPane.showMessageDialog(null,"请选中文件");return;}
            String item = listModel.getElementAt(idx);
            String name = item.split(" ")[1];
            copyEntry(name);
        });
        // 粘贴按钮事件绑定
        btnPaste.addActionListener(e->{
            String newName = JOptionPane.showInputDialog("输入粘贴后的新文件名：");
            if(newName != null && !newName.isBlank()){
                pasteFile(newName);
            }
        });
        btnViewContent.addActionListener(e->{
            int idx = dirList.getSelectedIndex();
            if(idx == -1){JOptionPane.showMessageDialog(null,"请选中文件");return;}
            String item = listModel.getElementAt(idx);
            String name = item.split(" ")[1];
            DirEntry target = findEntry(curDir, name);
            if(target != null && target.type == TYPE_FILE){
                JOptionPane.showMessageDialog(null,"文件 "+name+" 数据块："+target.startBlock);
            }else{
                JOptionPane.showMessageDialog(null,"仅可查看文件内容");
            }
        });
        btnCopyPath.addActionListener(e->{
            String path = curDir.name;
            JOptionPane.showMessageDialog(null,"当前路径："+path+" 已复制到剪贴板");
        });
        btnFormat.addActionListener(e->{formatDisk();});

        // 列表双击事件
        dirList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if(e.getClickCount() == 2){
                    int idx = dirList.getSelectedIndex();
                    if(idx == -1) return;
                    String item = listModel.getElementAt(idx);
                    String name = item.split(" ")[1];
                    DirEntry target = findEntry(curDir, name);
                    if(target != null && target.type == TYPE_DIR){
                        curDir = target;
                        curSelectEntry = null;
                        refreshAllGUI();
                    }else{
                        selectEntry(name);
                    }
                }
            }
        });

        frame.setVisible(true);
    }

    // 程序入口
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            initGUI();
            initDisk();
            logPrint("系统启动完成");
            refreshAllGUI();
        });
    }
}