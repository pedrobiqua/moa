package moa.classifiers.lazy.neighboursearch;

import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.Instances;

import java.util.Arrays;

public class SwappingKDTrees extends NearestNeighbourSearch {

    ///  Auxiliar Classes

    /**
     * Represents a node in the KDTree, storing a data instance,
     * its splitting value and dimension, references to its children,
     * and deletion status.
     */
    private static class Node {
        /** Instance point **/
        private final Instance instance;
        /** Value split **/
        private final double splitValue;
        /** The axis used to split the data at this node. */
        private final int splitDim;
        /** The left child of this node. */
        private Node left;
        /** The right child of this node. */
        private Node right;
        /** Indicates whether this node has been deleted. */
        private Boolean deleted;

        /**
         * Initializes a node with the specified instance and axis.
         */
        Node(Instance instance, int splitDim, double value) {
            this.instance = instance;
            this.splitDim = splitDim;
            this.splitValue = value;

            left = null;
            right = null;
            deleted = false;
        }

        /**
         * Returns the value of the point corresponding to the specified axis.
         *
         * @return the point's value on the corresponding axis
         */
        double getSplitValue() { return splitValue; }

        int getSplitDim() { return splitDim; }

        /**
         * Returns the instance of the Node
         * @return Instance point
         */
        public Instance getInstance() {
            return instance;
        }


    }

    /**
     * Represents a KDTree structure, maintaining a reference to its
     * root node and the number of active nodes in the tree.
     */
    private static class KDTree {
        /** The root node of the KDTree. */
        public Node root = null;
        /** The number of active nodes in the KDTree. */
        public int treeSize = 0;
        /**
         * Checks whether the KDTree has been completely deleted.
         *
         * @return true if the tree contains no active nodes, false otherwise.
         */
        public boolean isDeleted() {
            return treeSize == 0;
        }
    }

    /**
     * Implements a fixed-capacity circular queue to store references
     * to KDTree nodes, allowing efficient insertion and removal
     * following the FIFO (First-In, First-Out) principle.
     */
    private static class CircularQueue {
        /** Fixed-size array used to store the queue elements. */
        private final Node[] arr;
        // /** Index of the last element in the queue. */
        // private int last;
        /** Index of the front element in the queue. */
        private int front;
        /** Current number of elements in the queue. */
        private int size;
        /** Maximum capacity of the queue. */
        private final int capacity;

        /**
         * Initializes the circular queue with the specified capacity.
         *
         * @param cap The maximum number of elements the queue can hold.
         */
        public CircularQueue(int cap) {
            capacity = cap;
            arr = new Node[capacity];
            front = 0;
            size = 0;
        }

        /**
         * Inserts a node at the rear of the queue.
         *
         * @param x The node to be inserted.
         */
        public void enqueue(Node x) {
            if (size == capacity) {
                System.out.println("Queue is full!");
                return;
            }
            int rear = (front + size) % capacity;
            arr[rear] = x;
            // last = rear;
            size++;
        }

        /**
         * Removes and returns the node at the front of the queue.
         *
         * @return The removed node, or null if the queue is empty.
         */
        public Node dequeue() {
            if (size == 0) {
                System.out.println("Queue is empty!");
                return null;
            }
            Node res = arr[front];
            front = (front + 1) % capacity;
            size--;
            return res;
        }

        /**
         * Returns the current number of elements in the queue.
         *
         * @return The current queue size.
         */
        public int getSize() { return size; }
    }

    private static class HeapElement {
        private final Node node;
        private final double distance;

        public HeapElement(Node node, double distance) {
            this.node = node;
            this.distance = distance;
        }

        public Node getNode() {
            return node;
        }

        public double getDistance() {
            return distance;
        }

        @Override
        public String toString() {
            return "HeapElement{" +
                    "node=" + node +
                    ", distance=" + distance +
                    '}';
        }
    }

    private static class Heap {

        private final HeapElement[] heap;
        private int size;

        /** the kth nearest ones. */
        HeapElement[] kthNearestHeap = null;
        /** The number of kth nearest elements. */
        int kthNearestSize = 0;
        /** the initial size of the heap. */
        int initSize=10;

        public Heap(int capacity) {
            this.heap = new HeapElement[capacity];
            this.size = -1;
        }

        public int size() { return size + 1; }

        public HeapElement peek() { return heap[0]; }

        public HeapElement get() throws Exception {
            if (heap.length == 0)
                throw new Exception("No elements present in the heap");

            HeapElement result = heap[0];
            heap[0] = heap[size--];
            heap[size+1] = null;
            downheap();
            return result;
        }

        /**
         * adds the value to the heap.
         *
         * @param node The node
         * @param distance The distance
         * @throws Exception If the heap gets too large
         */
        public void put(Node node, double distance) throws Exception {
            if(size+1>=heap.length)
                throw new Exception("the number of elements cannot exceed the "+
                        "initially set maximum limit");
            size++;
            heap[size] = new HeapElement(node, distance);
            upheap();
        }

        /**
         * Puts an element by substituting it in place of
         * the top most element.
         *
         * @param node	     		the node
         * @param distance			the distance
         * @throws Exception	if distance is smaller than that of the head
         * 				element
         */
        public void putBySubstitute(Node node, double distance) throws Exception {
            HeapElement head = get();
            put(node, distance);

            if (head.getDistance() == heap[0].distance) putKthNearest(head.getNode(), head.getDistance());
            else if(head.distance > heap[0].distance) { //Utils.gr(head.distance, m_heap[1].distance)) {
                kthNearestHeap = null;
                kthNearestSize = 0;
                initSize = 10;
            }
            else if(head.distance < heap[0].distance) {
                throw new Exception("The substituted element is smaller than the "+
                        "head element. put() should have been called "+
                        "in place of putBySubstitute()");
            }

        }

        /**
         * Stores kth nearest elements (if there are
         * more than one).
         * @param node			    the node
         * @param distance			the distance
         */
        public void putKthNearest(Node node, double distance) {
            if (kthNearestHeap == null)
                kthNearestHeap = new HeapElement[initSize];
            if (kthNearestSize >= kthNearestHeap.length) {
                initSize += initSize;
                HeapElement[] temp = new HeapElement[initSize];
                System.arraycopy(kthNearestHeap, 0, temp, 0, kthNearestHeap.length);
                kthNearestHeap = temp;
            }
            kthNearestHeap[kthNearestSize++] = new HeapElement(node, distance);
        }

        /**
         * returns the kth nearest element or null if none there.
         *
         * @return			the kth nearest element
         */
        public HeapElement getKthNearest() {
            if(kthNearestSize == 0) return null;
            kthNearestSize--;
            return kthNearestHeap[kthNearestSize];
        }

        /**
         * returns the number of k nearest.
         *
         * @return the number of k nearest
         * @see			#kthNearestSize
         */
        public int noOfKthNearest() {
            return kthNearestSize;
        }

        @Override
        public String toString() {
            return "heap=" + Arrays.toString(heap) +
                    ", duplicates=" + Arrays.toString(kthNearestHeap) +
                    ", size=" + size();
        }

        private void upheap() {
            int index = size;
            int parentIndex = (index - 1) / 2;
            while (parentIndex >= 0 &&
                    heap[index].distance > heap[parentIndex].distance) {
                swap(index, parentIndex);
                index = parentIndex;
                parentIndex = (index - 1) / 2;
            }
        }

        private void downheap() {
            if (size == -1) return;
            int index = 0;
            while (index <= size) {
                int leftIndex = 2*index+1;
                int rightIndex = 2*index+2;
                if (leftIndex > size) break;
                int childToSwap = rightIndex > size ? leftIndex : heap[leftIndex].distance > heap[rightIndex].distance ? leftIndex : rightIndex;
                if (heap[index].distance > heap[childToSwap].distance) break;
                swap(index, childToSwap);
                index = childToSwap;
            }
        }

        /**
         * Swap elements in heap
         * @param first The first index
         * @param second The second index
         */
        private void swap(int first, int second) {
            HeapElement temp = heap[first];
            heap[first] = heap[second];
            heap[second] = temp;
        }
    }

    /// Atributes Swapping KDTrees Class

    /** Tree Old root **/
    private KDTree treeOld;
    /** Tree New root **/
    private KDTree treeNew;
    /** Number of dimensions **/
    private int numDim;
    /** Window size **/
    private final int windowSize;
    /** Circular queue instances **/
    private final CircularQueue queue;
    /** Distances kNN **/
    private double[] m_DistanceList;


    public SwappingKDTrees(int windowSize) {
        this.windowSize = windowSize;
        this.queue = new CircularQueue(windowSize);
        this.treeOld = new KDTree();
        this.treeNew = new KDTree();
    }

    @Override
    public Instance nearestNeighbour(Instance target) throws Exception {
        return (kNearestNeighbours(target, 1)).instance(0);
    }

    @Override
    public Instances kNearestNeighbours(Instance target, int k) throws Exception {
        checkMissing(target);

        // Heaps
        Heap heapGlobal = new Heap(k);
        Heap heapOld = new Heap(k);
        Heap heapNew = null;

        findNearestNeighbours(target, treeOld.root, k, heapOld, heapGlobal, 0);
        if (treeNew.treeSize > 0) {
            heapNew = new Heap(k);
            findNearestNeighbours(target, treeNew.root, k, heapNew, heapGlobal, 0);
        }

        if (heapNew != null)
            return buildNeighbors(heapGlobal);
        return buildNeighbors(heapOld);
    }

    /**
     * Builds the collection of nearest neighbor instances by extracting
     * the elements stored in the heap, including those tied at the
     * k-th nearest neighbor distance. The corresponding distances are
     * post-processed before returning the instances.
     *
     * @param heap the heap containing the nearest neighbors
     * @return the collection of nearest neighbor instances
     * @throws Exception if an error occurs while extracting or processing
     *         the distances
     */
    private Instances buildNeighbors(Heap heap) throws Exception {
        Instances neighbours = new Instances(m_Instances, (heap.size() + heap
                .noOfKthNearest()));
        m_DistanceList = new double[heap.size() + heap.noOfKthNearest()];
        Node[] nodes = new Node[heap.size() + heap.noOfKthNearest()];
        int i = nodes.length - 1;
        HeapElement h;
        while (heap.noOfKthNearest() > 0) {
            h = heap.getKthNearest();
            if (h != null) {
                nodes[i] = h.getNode();
                m_DistanceList[i] = h.distance;
            }
            i--;
        }
        while (heap.size() > 0) {
            h = heap.get();
            nodes[i] = h.getNode();
            m_DistanceList[i] = h.distance;
            i--;
        }
        m_DistanceFunction.postProcessDistances(m_DistanceList);

        for (Node node : nodes) {
            neighbours.add(node.getInstance());
        }

        return neighbours;
    }

    /**
     * Searches for the k nearest neighbours of the target instance
     * in the KDTree using a recursive traversal strategy. The
     * neighbours found are maintained in a heap to efficiently
     * keep track of the closest instances.
     *
     * @param target The instance for which the nearest neighbours are searched.
     * @param node The current node being visited in the KDTree.
     * @param k The number of nearest neighbours to be found.
     * @param heap The heap used to maintain the k nearest neighbours.
     * @param depth The current depth in the KDTree traversal.
     * @throws Exception If an error occurs during the search.
     */
    private void findNearestNeighbours(Instance target, Node node, int k, Heap heap, Heap heapGlobal, int depth) throws Exception {

        // Se a subárvore já está apagada nem ve.
        if (node == null) {
            return;
        }

        Node best, other;
        if (target.value(node.getSplitDim()) <= node.getSplitValue()) {
            best = node.left;
            other = node.right;
        } else {
            best = node.right;
            other = node.left;
        }

        findNearestNeighbours(target, best, k, heap, heapGlobal, depth + 1);

        // Computes the distance and adds the node to the heap if it is closer than the current neighbors.
        if (!node.deleted) {
            double distNode;
            if (heap.size() < k) {
                distNode = m_DistanceFunction.distance(
                        target,
                        node.getInstance(),
                        Double.POSITIVE_INFINITY);
                heap.put(node, distNode);
            } else {
                HeapElement worst = heap.peek();
                distNode = m_DistanceFunction.distance(
                        target,
                        node.getInstance(),
                        worst.distance);
                if (distNode < worst.distance) {
                    heap.putBySubstitute(node, distNode);
                } else if (distNode == worst.distance) {
                    heap.putKthNearest(node, distNode);
                }
            }
            // Atualiza heap global
            updateGlobalHeap(node, distNode, k, heapGlobal);
        }

        // Computes the squared distance to the splitting hyperplane.
        double planeDist = m_DistanceFunction.sqDifference(
                node.getSplitDim(),
                target.value(node.getSplitDim()),
                node.getSplitValue());

        // If the distance is within the search radius, checks the other subtree.
        if (heap.size() < k || planeDist <= heap.peek().distance) {
            findNearestNeighbours(target, other, k, heap, heapGlobal, depth + 1);
        }
    }

    /**
     * Updates the global heap
     *
     * @param node         Node
     * @param distance     Distance
     * @param k            k neighbours
     * @param heapGlobal   GlobalHeap
     * @throws Exception
     */
    private void updateGlobalHeap(
            Node node,
            double distance,
            int k,
            Heap heapGlobal) throws Exception {

        if (heapGlobal.size() < k) {
            heapGlobal.put(node, distance);

        } else {
            HeapElement worst = heapGlobal.peek();

            if (distance < worst.distance) {
                heapGlobal.putBySubstitute(node, distance);

            } else if (distance == worst.distance) {
                heapGlobal.putKthNearest(node, distance);
            }
        }
    }

    /**
     * Returns the distances of the k nearest neighbours found
     * during the last call to kNearestNeighbours().
     *
     * @return an array containing the distances of the nearest neighbours
     * @throws Exception if the tree has not been supplied with a set of
     * instances or if getDistances() is called before
     * kNearestNeighbours()
     */
    @Override
    public double[] getDistances() throws Exception {
        if (m_Instances == null || m_DistanceList == null)
            throw new Exception("The tree has not been supplied with a set of "
                    + "instances or getDistances() has been called "
                    + "before calling kNearestNeighbours().");
        return m_DistanceList;
    }

    /**
     * Returns the current number of elements stored in the queue.
     *
     * @return the number of elements in the queue
     */
    public int getQueueSize() {
        return queue.getSize();
    }

    @Override
    public void setInstances(Instances insts) throws Exception {
        super.setInstances(insts);
        m_DistanceFunction.setDontNormalize(true);
        m_DistanceFunction.setInstances(insts);

    }

    /**
     * Updates the KDTree with a new instance, maintaining a sliding
     * window of a fixed size. New instances are initially inserted
     * into the old tree until the window is full. Afterwards, the
     * oldest instance is removed using lazy deletion, and new instances
     * are inserted into the new tree. When all nodes in the old tree
     * have been deleted, the trees are swapped.
     *
     * @param ins The new instance to be inserted into the KDTree.
     * @throws Exception If the instance contains missing values.
     */
    @Override
    public void update(Instance ins) throws Exception {
        checkMissing(ins);
        // Init number of dimensions
        if (numDim == 0) numDim = ins.numAttributes() - 1;

        if (queue.getSize() < windowSize) {
            Node inserted = insert(ins, treeOld);
            queue.enqueue(inserted);
        } else {
            // Sliding window
            Node removed = queue.dequeue();
            lazyDelete(removed, treeOld);

            Node inserted = insert(ins, treeNew);
            queue.enqueue(inserted);

            if (treeOld.isDeleted()) {
                // Swap tree
                treeOld = treeNew;
                treeNew = new KDTree();
            }
        }
    }

    /**
     * Inserts a new instance into the specified KDTree following the
     * KD-Tree splitting rules. The splitting dimension is determined
     * by the depth of the inserted node, cycling through all dimensions.
     * The tree size is incremented, and a reference to the newly
     * inserted node is returned.
     *
     * @param inst The instance to be inserted into the KDTree.
     * @param tree The KDTree where the instance will be inserted.
     * @return The newly created node containing the inserted instance.
     */
    private Node insert(Instance inst, KDTree tree) {
        if (tree.root == null) {
            int splitDim = 0;
            Node node = new Node(inst, splitDim, inst.value(splitDim));
            tree.root = node;
            tree.treeSize++;
            return node;
        }
        Node node = tree.root;
        Node prev = null;
        int depth = 0;
        while (node != null) {
            prev = node;
            if (inst.value(node.splitDim) <= node.getSplitValue())
                node = node.left;
            else
                node = node.right;
            depth++;
        }
        int splitDim = depth % this.numDim;
        Node inserted = new Node(inst, splitDim, inst.value(splitDim));
        if (inst.value(prev.splitDim) <= prev.getSplitValue())
            prev.left = inserted;
        else
            prev.right = inserted;
        tree.treeSize++;
        return inserted;
    }

    /**
     * Performs a lazy deletion of the given node in the specified KDTree.
     * The node is marked as deleted without physically removing it from
     * the tree, and the tree size is decremented accordingly.
     *
     * @param node The node to be lazily deleted.
     * @param tree The KDTree containing the node.
     */
    private void lazyDelete(Node node, KDTree tree) {
        if (node != null && !node.deleted) {
            node.deleted = true;
            tree.treeSize--;
        }
    }

    /**
     * Checks if there is any missing value in the given
     * instance.
     *
     * @param ins The instance to check missing values in.
     * @throws Exception If there is a missing value in the
     *                   instance.
     */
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

    /**
     * Prints the KDTree structures in Graphviz DOT format, displaying
     * the initial and new trees as separate clusters. This allows
     * both trees to be visualized together, making it easier to
     * inspect their structure and the sliding window mechanism.
     */
    public void printTree() {
        System.out.println("digraph KDTree {");
        System.out.println("    node [shape=box];");
        System.out.println("    compound=true;");
        System.out.println("    rankdir=TB;");

        System.out.println("    subgraph cluster_init {");
        System.out.println("        label=\"Árvore Inicial\";");
        inorder(treeOld.root); // primeira árvore
        System.out.println("    }");

        if (treeNew != null) {
            System.out.println("    subgraph cluster_new {");
            System.out.println("        label=\"Árvore Nova\";");
            inorder(treeNew.root); // segunda árvore
            System.out.println("    }");
        }

        System.out.println("}");
    }

    /**
     * Traverses the KDTree recursively using an inorder traversal
     * and prints each node and its connections in Graphviz DOT format.
     * Deleted nodes are displayed in red, while active nodes are
     * displayed in black. Each node displays its splitting dimension
     * and splitting value, with edges identifying left and right
     * child relationships.
     *
     * @param node The current node being visited.
     */
    private void inorder(Node node) {
        if (node == null) {
            return;
        }
        inorder(node.left);
        String color = node.deleted ? "red" : "black";
        System.out.printf(
                "    n%d [label=\"axis: %d\\nsplit: %s\", color=\"%s\"];%n",
                System.identityHashCode(node),
                node.splitDim,
                node.getSplitValue(),
                color
        );
        if (node.left != null) {
            System.out.printf(
                    "    n%d -> n%d [label=\"left\"];%n",
                    System.identityHashCode(node),
                    System.identityHashCode(node.left)
            );
        }
        if (node.right != null) {
            System.out.printf(
                    "    n%d -> n%d [label=\"right\"];%n",
                    System.identityHashCode(node),
                    System.identityHashCode(node.right)
            );
        }
        inorder(node.right);
    }
}