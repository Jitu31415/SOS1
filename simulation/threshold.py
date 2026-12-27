"""When does a crowd of phones become one network?

Phones are dropped at random on a square (edges wrap around) and two of them are linked when they
are within Bluetooth range r of each other. The only number that matters is the average number of
phones in range of each phone:

    k = density * pi * r^2

Percolation theory puts the threshold for an endless area at k = 4.512. This script checks that
by brute force. It needs numpy and scipy, and takes well under a minute.
"""
import numpy as np
from scipy.sparse import coo_matrix
from scipy.sparse.csgraph import connected_components
from scipy.spatial import cKDTree

THEORY = 4.512


def reached(n, k, rng):
    """Share of all phones that an SOS from one random phone can get to."""
    pairs = cKDTree(rng.random((n, 2)), boxsize=1).query_pairs(np.sqrt(k / (np.pi * n)), output_type="ndarray")
    graph = coo_matrix((np.ones(len(pairs)), (pairs[:, 0], pairs[:, 1])), shape=(n, n))
    sizes = np.bincount(connected_components(graph, directed=False)[1])
    return (sizes.astype(float) ** 2).sum() / n**2, sizes.max() / n


if __name__ == "__main__":
    rng = np.random.default_rng(1)
    ks = [1, 2, 3, 3.5, 4, 4.25, 4.5, 4.75, 5, 5.5, 6, 7, 8, 10]
    sizes = [500, 4000, 32000]
    print("phones reached by one SOS, on average")
    print("  k   " + "".join(f"{n:>9}" for n in sizes) + "   phones in the area")
    for k in ks:
        print(f"{k:5.2f} " + "".join(f"{np.mean([reached(n, k, rng)[0] for _ in range(max(8, 60000 // n))]):9.1%}" for n in sizes))
    print("\nphones with the app needed per square km")
    for r in (10, 20, 30, 50):
        per_km2 = lambda k: k / (np.pi * (r / 1000) ** 2)
        print(f"  range {r:>2} m: threshold {per_km2(THEORY):7,.0f}   reliable (k = 7) {per_km2(7):7,.0f}")
