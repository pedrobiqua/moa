package moa.classifiers.lazy.neighboursearch;

import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.Instances;
import com.yahoo.labs.samoa.instances.InstancesHeader;

import java.util.Arrays;

/**
 * Sequential (single-thread) port of the ikd-Tree (Cai, Xu, Zhang, 2021) to MOA.
 *
 * Port of hku-mars/ikd-Tree with the parallel re-build, box-wise operations and
 * down-sampling removed. Operations kept:
 *   - insert (Add_by_point)      -> {@link #insert(Instance)} / {@link #update(Instance)}
 *   - lazy delete (Delete_by_point) -> {@link #lazyDelete(Instance)}
 *   - kNN with bounding-box pruning (Search) -> {@link #kNearestNeighbours(Instance, int)}
 *   - balanced build (BuildTree)  -> {@link #build(Instances)}
 *
 * Like the original, the kNN prune uses the per-node bounding box ("range") and
 * assumes a squared-Euclidean style distance: the box distance is the sum of
 * m_DistanceFunction.sqDifference() over the attributes. Not thread-safe.
 */
public class IKDTree extends NearestNeighbourSearch {

    /** Subtrees with this many nodes or fewer are never re-built (Minimal_Unbalanced_Tree_Size). */
    private static final int MINIMAL_UNBALANCED_TREE_SIZE = 10;

    // ------------------------------------------------------------------ Node

    private static final class Node {
        final Instance point;
        Node left, right;
        final int axis;                 // index into attIdx (0..numDim-1)

        int treeSize, invalidNum;
        boolean deleted, treeDeleted;

        // Bounding box of the *valid* (non-deleted) points of the subtree.
        final double[] min, max;

        Node(Instance point, int axis, int numDim) {
            this.point = point;
            this.axis = axis;
            this.min = new double[numDim];
            this.max = new double[numDim];
        }
    }

    // ------------------------------------------------------------ kNN max-heap

    /** Fixed-capacity binary max-heap keyed on distance (MANUAL_HEAP in the C++). */
    private static final class KnnHeap {
        final Instance[] inst;
        final double[] dist;
        int size = 0;

        KnnHeap(int capacity) {
            inst = new Instance[capacity];
            dist = new double[capacity];
        }

        double top() {
            return dist[0];
        }

        void push(Instance i, double d) {
            int c = size++;
            while (c > 0) {
                int p = (c - 1) >>> 1;
                if (dist[p] >= d) break;
                dist[c] = dist[p];
                inst[c] = inst[p];
                c = p;
            }
            dist[c] = d;
            inst[c] = i;
        }

        /** Places (i, d) at the root and restores the heap property (size unchanged). */
        void siftDown(Instance i, double d) {
            int p = 0;
            while (true) {
                int c = 2 * p + 1;
                if (c >= size) break;
                if (c + 1 < size && dist[c + 1] > dist[c]) c++;
                if (dist[c] <= d) break;
                dist[p] = dist[c];
                inst[p] = inst[c];
                p = c;
            }
            dist[p] = d;
            inst[p] = i;
        }

        void pop() {
            int last = --size;
            Instance li = inst[last];
            double ld = dist[last];
            inst[last] = null;
            if (last > 0) siftDown(li, ld);
        }
    }

    // ---------------------------------------------------------------- fields

    private final double alphaDel;   // delete_criterion_param (paper: alpha_del)
    private final double alphaBal;   // balance_criterion_param (paper: alpha_bal)

    private InstancesHeader header;
    private Node root;
    private int numDim;
    private int[] attIdx;            // dimension d -> attribute index (class excluded)

    private double[] m_DistanceList;

    // scratch / per-operation state
    private boolean found;
    private int flattenPos;
    private double[] scratchMin, scratchMax;

    // per-query state
    private Instance qInst;
    private double[] qVals;
    private int qK;
    private KnnHeap qHeap;

    // statistics (useful to compare against the C++ version)
    private long rebuildCount = 0;
    private long rebuiltNodes = 0;

    public IKDTree() {
        this(0.5, 0.6);
    }

    public IKDTree(double alphaDel, double alphaBal) {
        this.alphaDel = alphaDel;
        this.alphaBal = alphaBal;
    }

    // ------------------------------------------------------------ public API

    /** Bulk build (Build() in the C++). Discards the current tree. */
    public void build(Instances insts) throws Exception {
        root = null;
        int n = insts.size();
        if (n == 0) return;
        Instance[] storage = new Instance[n];
        for (int i = 0; i < n; i++) {
            Instance ins = insts.instance(i);
            checkMissing(ins);
            storage[i] = ins;
        }
        init(storage[0]);
        root = buildTree(storage, 0, n - 1);
    }

    /** Inserts one instance (Add_by_point). */
    public void insert(Instance ins) throws Exception {
        checkMissing(ins);
        init(ins);
        // If the distance function keeps min/max ranges for normalisation and you want
        // them to follow the stream, call m_DistanceFunction.update(ins) here.
        root = add(root, ins, -1);
    }

    @Override
    public void update(Instance ins) throws Exception {
        insert(ins);
    }

    /**
     * Lazy delete (Delete_by_point): marks the node as deleted, the point is physically
     * removed only when a re-build covers it.
     *
     * @return true if a matching, not yet deleted instance was found
     */
    public boolean lazyDelete(Instance ins) {
        if (root == null) return false;
        found = false;
        root = delete(root, ins);
        return found;
    }

    /** Number of nodes physically in the tree (including lazily deleted ones). */
    public int size() {
        return root == null ? 0 : root.treeSize;
    }

    /** Number of valid (non-deleted) instances. */
    public int validSize() {
        return root == null ? 0 : root.treeSize - root.invalidNum;
    }

    public int height() {
        return height(root);
    }

    public long getRebuildCount() {
        return rebuildCount;
    }

    public long getRebuiltNodes() {
        return rebuiltNodes;
    }

    @Override
    public Instance nearestNeighbour(Instance target) throws Exception {
        return kNearestNeighbours(target, 1).instance(0);
    }

    /**
     * Returns the k nearest valid instances, nearest first. The i-th distance of
     * {@link #getDistances()} corresponds to the i-th returned instance.
     */
    @Override
    public Instances kNearestNeighbours(Instance target, int k) throws Exception {
        if (header == null)
            throw new Exception("The tree is empty: insert/build before calling kNearestNeighbours().");

        if (root == null || k <= 0 || root.treeSize == root.invalidNum) {
            m_DistanceList = new double[0];
            return new Instances(header, 0);
        }

        qInst = target;
        qK = k;
        qHeap = new KnnHeap(Math.min(k, root.treeSize));
        if (qVals == null) qVals = new double[numDim];
        for (int d = 0; d < numDim; d++) qVals[d] = target.value(attIdx[d]);

        search(root);

        int n = qHeap.size;
        Instance[] out = new Instance[n];
        m_DistanceList = new double[n];
        for (int i = n - 1; i >= 0; i--) {          // max-heap: pops farthest first
            out[i] = qHeap.inst[0];
            m_DistanceList[i] = qHeap.dist[0];
            qHeap.pop();
        }
        qInst = null;
        qHeap = null;

        m_DistanceFunction.postProcessDistances(m_DistanceList);
        Instances neighbours = new Instances(header, n);
        for (Instance ins : out) neighbours.add(ins);
        return neighbours;
    }

    @Override
    public double[] getDistances() throws Exception {
        if (m_DistanceList == null)
            throw new Exception("The tree has not been supplied with a set of "
                    + "instances or getDistances() has been called "
                    + "before calling kNearestNeighbours().");
        return m_DistanceList;
    }

    // ------------------------------------------------------------ kNN search

    /** Port of KD_TREE::Search (without max_dist and without multi-thread locking). */
    private void search(Node node) {
        if (node == null || node.treeDeleted) return;

        KnnHeap q = qHeap;
        if (!node.deleted) {
            double cutoff = q.size < qK ? Double.POSITIVE_INFINITY : q.top();
            double dist = m_DistanceFunction.distance(node.point, qInst, cutoff);
            if (q.size < qK) q.push(node.point, dist);
            else if (dist < q.top()) q.siftDown(node.point, dist);
        }

        double dl = boxDist(node.left);
        double dr = boxDist(node.right);

        if (q.size < qK || (dl < q.top() && dr < q.top())) {
            if (dl <= dr) {
                search(node.left);
                if (q.size < qK || dr < q.top()) search(node.right);
            } else {
                search(node.right);
                if (q.size < qK || dl < q.top()) search(node.left);
            }
        } else {
            if (dl < q.top()) search(node.left);
            if (dr < q.top()) search(node.right);
        }
    }

    /** Port of calc_box_dist: squared distance from the query to the node's bounding box. */
    private double boxDist(Node n) {
        if (n == null) return Double.POSITIVE_INFINITY;
        double s = 0.0;
        for (int d = 0; d < numDim; d++) {
            double v = qVals[d];
            if (v < n.min[d]) s += m_DistanceFunction.sqDifference(attIdx[d], v, n.min[d]);
            else if (v > n.max[d]) s += m_DistanceFunction.sqDifference(attIdx[d], v, n.max[d]);
        }
        return s;
    }

    // ---------------------------------------------------------------- insert

    /** Port of Add_by_point (allow_rebuild = true). Strictly smaller goes left, otherwise right. */
    private Node add(Node node, Instance p, int fatherAxis) {
        if (node == null) {
            Node n = new Node(p, (fatherAxis + 1) % numDim, numDim);
            pullUp(n);
            return n;
        }
        if (p.value(attIdx[node.axis]) < node.point.value(attIdx[node.axis]))
            node.left = add(node.left, p, node.axis);
        else
            node.right = add(node.right, p, node.axis);

        pullUp(node);
        if (criterionCheck(node)) node = rebuild(node);
        return node;
    }

    // ----------------------------------------------------------- lazy delete

    /**
     * Port of Delete_by_point. Differences from the C++:
     *  - when the coordinate on the split axis is equal, both children are searched,
     *    because a bulk build (nth_element) may leave equal values on either side;
     *  - the matching node recomputes its own attributes (pullUp) before returning.
     * As in the C++, the node that was found is not itself checked for re-build;
     * its ancestors are.
     */
    private Node delete(Node node, Instance target) {
        if (node == null || node.treeDeleted) return node;

        if (!node.deleted && sameInstance(node.point, target)) {
            node.deleted = true;
            found = true;
            pullUp(node);
            return node;
        }

        double tv = target.value(attIdx[node.axis]);
        double nv = node.point.value(attIdx[node.axis]);
        if (tv < nv) {
            node.left = delete(node.left, target);
        } else if (tv > nv) {
            node.right = delete(node.right, target);
        } else {
            node.left = delete(node.left, target);
            if (!found) node.right = delete(node.right, target);
        }

        if (found) {
            pullUp(node);
            if (criterionCheck(node)) node = rebuild(node);
        }
        return node;
    }

    /** Same object, or same features and same class value. */
    private boolean sameInstance(Instance a, Instance b) {
        if (a == b) return true;
        for (int d = 0; d < numDim; d++)
            if (a.value(attIdx[d]) != b.value(attIdx[d])) return false;
        return a.classIndex() < 0 || a.classValue() == b.classValue();
    }

    // -------------------------------------------------- balance / re-building

    /** Port of Criterion_Check: alpha_del and alpha_bal criteria. */
    private boolean criterionCheck(Node t) {
        if (t.treeSize <= MINIMAL_UNBALANCED_TREE_SIZE) return false;
        Node son = (t.left != null) ? t.left : t.right;
        double deleteEvaluation = (double) t.invalidNum / t.treeSize;
        double balanceEvaluation = (double) son.treeSize / (t.treeSize - 1);
        if (deleteEvaluation > alphaDel) return true;
        return balanceEvaluation > alphaBal || balanceEvaluation < 1.0 - alphaBal;
    }

    /** Single-thread Rebuild: flatten valid points, build a perfectly balanced subtree. */
    private Node rebuild(Node node) {
        int n = node.treeSize - node.invalidNum;
        Instance[] storage = new Instance[n];
        flattenPos = 0;
        flatten(node, storage);
        rebuildCount++;
        rebuiltNodes += n;
        return buildTree(storage, 0, n - 1);
    }

    private void flatten(Node node, Instance[] storage) {
        if (node == null || node.treeDeleted) return;
        if (!node.deleted) storage[flattenPos++] = node.point;
        flatten(node.left, storage);
        flatten(node.right, storage);
    }

    /** Port of BuildTree: split on the axis of maximal range at the median position. */
    private Node buildTree(Instance[] s, int l, int r) {
        if (l > r) return null;
        int mid = (l + r) >>> 1;

        Arrays.fill(scratchMin, Double.POSITIVE_INFINITY);
        Arrays.fill(scratchMax, Double.NEGATIVE_INFINITY);
        for (int i = l; i <= r; i++) {
            Instance ins = s[i];
            for (int d = 0; d < numDim; d++) {
                double v = ins.value(attIdx[d]);
                if (v < scratchMin[d]) scratchMin[d] = v;
                if (v > scratchMax[d]) scratchMax[d] = v;
            }
        }
        int axis = 0;
        double best = scratchMax[0] - scratchMin[0];
        for (int d = 1; d < numDim; d++) {
            double range = scratchMax[d] - scratchMin[d];
            if (range > best) {
                best = range;
                axis = d;
            }
        }

        nthElement(s, l, r, mid, attIdx[axis]);

        Node t = new Node(s[mid], axis, numDim);
        t.left = buildTree(s, l, mid - 1);
        t.right = buildTree(s, mid + 1, r);
        pullUp(t);
        return t;
    }

    /**
     * std::nth_element equivalent: afterwards s[nth] is the element that would be there
     * if [lo, hi] were sorted by attribute attr; smaller-or-equal values are on its left,
     * greater-or-equal on its right. Iterative 3-way quickselect (safe with duplicates).
     */
    private static void nthElement(Instance[] s, int lo, int hi, int nth, int attr) {
        while (lo < hi) {
            double a = s[lo].value(attr);
            double b = s[(lo + hi) >>> 1].value(attr);
            double c = s[hi].value(attr);
            double pivot = Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));

            int lt = lo, gt = hi, i = lo;
            while (i <= gt) {
                double v = s[i].value(attr);
                if (v < pivot) {
                    swap(s, lt++, i++);
                } else if (v > pivot) {
                    swap(s, i, gt--);
                } else {
                    i++;
                }
            }
            if (nth < lt) hi = lt - 1;
            else if (nth > gt) lo = gt + 1;
            else return;
        }
    }

    private static void swap(Instance[] s, int i, int j) {
        Instance t = s[i];
        s[i] = s[j];
        s[j] = t;
    }

    /**
     * Port of Update (Pullup): treeSize, invalidNum, treeDeleted and the bounding box
     * of the valid points of the subtree.
     */
    private void pullUp(Node n) {
        Node l = n.left, r = n.right;

        int size = 1;
        int invalid = n.deleted ? 1 : 0;
        boolean allDeleted = n.deleted;
        if (l != null) {
            size += l.treeSize;
            invalid += l.invalidNum;
            allDeleted &= l.treeDeleted;
        }
        if (r != null) {
            size += r.treeSize;
            invalid += r.invalidNum;
            allDeleted &= r.treeDeleted;
        }
        n.treeSize = size;
        n.invalidNum = invalid;
        n.treeDeleted = allDeleted;

        double[] mn = n.min, mx = n.max;
        if (allDeleted) {                    // never used by the search; keep it finite
            for (int d = 0; d < numDim; d++) {
                double v = n.point.value(attIdx[d]);
                mn[d] = v;
                mx[d] = v;
            }
            return;
        }
        Arrays.fill(mn, Double.POSITIVE_INFINITY);
        Arrays.fill(mx, Double.NEGATIVE_INFINITY);
        if (!n.deleted) {
            for (int d = 0; d < numDim; d++) {
                double v = n.point.value(attIdx[d]);
                mn[d] = v;
                mx[d] = v;
            }
        }
        if (l != null && !l.treeDeleted) merge(mn, mx, l);
        if (r != null && !r.treeDeleted) merge(mn, mx, r);
    }

    private void merge(double[] mn, double[] mx, Node child) {
        for (int d = 0; d < numDim; d++) {
            if (child.min[d] < mn[d]) mn[d] = child.min[d];
            if (child.max[d] > mx[d]) mx[d] = child.max[d];
        }
    }

    private int height(Node n) {
        return n == null ? 0 : 1 + Math.max(height(n.left), height(n.right));
    }

    // ------------------------------------------------------------- utilities

    /** Lazily initialises the header and the attribute mapping (class attribute excluded). */
    private void init(Instance ins) {
        if (header != null) return;
        header = new InstancesHeader(ins.dataset());
        int classIdx = ins.classIndex();
        int n = ins.numAttributes();
        int[] tmp = new int[n];
        int c = 0;
        for (int j = 0; j < n; j++) if (j != classIdx) tmp[c++] = j;
        attIdx = Arrays.copyOf(tmp, c);
        numDim = c;
        scratchMin = new double[numDim];
        scratchMax = new double[numDim];
    }

    private void checkMissing(Instance ins) throws Exception {
        for (int j = 0; j < ins.numValues(); j++) {
            if (ins.index(j) != ins.classIndex())
                if (ins.isMissingSparse(j)) {
                    System.out.println(ins);
                    throw new Exception("ERROR: KDTree can not deal with missing "
                            + "values. Please run ReplaceMissingValues filter "
                            + "on the dataset before passing it on to the KDTree.");
                }
        }
    }
}